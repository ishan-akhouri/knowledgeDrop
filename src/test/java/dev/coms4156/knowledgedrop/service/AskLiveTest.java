package dev.coms4156.knowledgedrop.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.fail;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import com.jayway.jsonpath.JsonPath;
import dev.coms4156.knowledgedrop.api.dto.AskRequest;
import dev.coms4156.knowledgedrop.api.dto.AskResponse;
import dev.coms4156.knowledgedrop.api.dto.Citation;
import dev.coms4156.knowledgedrop.config.KnowledgeDropProperties;
import dev.coms4156.knowledgedrop.model.ClientRecord;
import dev.coms4156.knowledgedrop.model.DocumentRecord;
import dev.coms4156.knowledgedrop.model.DocumentStatus;
import dev.coms4156.knowledgedrop.repository.DocumentRepository;
import dev.coms4156.knowledgedrop.retrieval.EmbeddingClient;
import dev.coms4156.knowledgedrop.retrieval.LlmClient;
import dev.coms4156.knowledgedrop.retrieval.RankedChunk;
import dev.coms4156.knowledgedrop.retrieval.RetrievalService;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/**
 * Runs ask against the real Gemini API to check that the model follows {@link
 * AskService#SYSTEM_PROMPT}: it answers only from the excerpts, cites them as {@code [n]}, and
 * replies with the exact not-found sentence when the excerpts lack the answer.
 *
 * <p>Two levels:
 *
 * <ul>
 *   <li>Prompt tests: real {@link LlmClient}, retrieval replaced by fixed excerpts. They need only
 *       an LLM key, so they isolate the model's behaviour from retrieval quality.
 *   <li>End-to-end test: upload through the API, real ingestion (Tika, the embedding service,
 *       Elasticsearch), then {@code POST /knowledgeDrop/ask}. It also needs {@code docker compose
 *       up -d} and fails with a clear message if those services are down.
 * </ul>
 *
 * <p>Skipped unless an LLM key is configured ({@code LLM_API_KEY} in {@code .env} or the
 * environment), so CI and anyone without a key are not affected. To run it:
 *
 * <pre>
 * docker compose up -d
 * ./mvnw -Dtest=AskLiveTest test
 * </pre>
 *
 * <p>Makes 5 Gemini calls in total, small enough for the free tier.
 */
@SpringBootTest
@ActiveProfiles("test")
@Tag("live")
class AskLiveTest {

  private static final Duration INGEST_TIMEOUT = Duration.ofMinutes(3);

  /** Made-up facts, so a correct answer can only come from the excerpts. */
  private static final String FOUNDING =
      "The Zephyrine Lake Otter Sanctuary was founded in 1987 by marine biologist Ilsa Varnholt "
          + "to protect the lake's declining river otter population.";
  private static final String POPULATION =
      "In its first year the sanctuary counted only 14 otters. After a decade of wetland "
          + "restoration and a ban on gill nets, the population recovered to 212 otters by 2024.";
  private static final String UNRELATED =
      "The Basalt Point Harbor was rebuilt in 1995 with a breakwater of 400 meters and now "
          + "handles fishing boats, ferries, and a marina of 150 berths.";

  @Autowired private KnowledgeDropProperties properties;
  @Autowired private LlmClient llm;
  @Autowired private WebApplicationContext context;
  @Autowired private DocumentRepository documentRepository;
  @Autowired private IngestionService ingestionService;
  @Autowired private ElasticsearchClient elasticsearch;
  @Autowired private EmbeddingClient embeddings;

  private final UUID owner = UUID.randomUUID();
  private final ClientRecord client = new ClientRecord("ask-live", "hash");
  private final RetrievalService retrieval = mock(RetrievalService.class);
  private final List<UUID> uploaded = new ArrayList<>();
  private AskService service;

  @BeforeEach
  void setUp() {
    String apiKey = properties.llm().apiKey();
    assumeTrue(
        apiKey != null && !apiKey.isBlank(),
        "LLM_API_KEY is not set (in .env or the environment), skipping live ask tests");
    ReflectionTestUtils.setField(client, "id", owner);
    when(retrieval.hasReadyDocuments(owner)).thenReturn(true);
    service = new AskService(retrieval, llm, properties);
  }

  @AfterEach
  void tearDown() {
    for (UUID documentId : uploaded) {
      ingestionService.deleteChunks(documentId);
    }
  }

  // ---------------------------------------------------------------------------------------------
  // prompt tests: real LLM, fixed excerpts
  // ---------------------------------------------------------------------------------------------

  @Test
  void answersFromTheExcerptAndCitesOnlyIt() {
    Map<String, Citation> excerpts = givenExcerpts(UNRELATED, FOUNDING);

    AskResponse response = ask("In what year was the Zephyrine Lake Otter Sanctuary founded?");

    assertThat(response.answer()).contains("1987").containsPattern("\\[\\d+]");
    assertThat(response.answer()).doesNotStartWithIgnoringCase("here is");
    assertThat(response.citations())
        .as("only the founding excerpt supports the answer; answer was: %s", response.answer())
        .containsExactly(excerpts.get(FOUNDING));
  }

  @Test
  void combinesFactsFromSeveralExcerptsAndCitesEach() {
    Map<String, Citation> excerpts = givenExcerpts(FOUNDING, UNRELATED, POPULATION);

    AskResponse response = ask(
        "Who founded the otter sanctuary, and how many otters lived there in 2024?");

    assertThat(response.answer()).contains("Varnholt").contains("212");
    assertThat(response.citations())
        .as("answer was: %s", response.answer())
        .contains(excerpts.get(FOUNDING), excerpts.get(POPULATION))
        .doesNotContain(excerpts.get(UNRELATED));
  }

  @Test
  void repliesWithExactNotFoundSentenceWhenExcerptsLackTheAnswer() {
    givenExcerpts(FOUNDING, POPULATION);

    AskResponse response = ask("Who is the sanctuary's current treasurer?");

    assertThat(response.answer()).isEqualTo(AskService.NOT_FOUND_ANSWER);
    assertThat(response.citations()).isEmpty();
  }

  @Test
  void doesNotAnswerFromOutsideKnowledge() {
    givenExcerpts(FOUNDING, UNRELATED);

    AskResponse response = ask("What is the capital of France?");

    assertThat(response.answer())
        .as("the excerpts say nothing about France, so the model must not answer Paris")
        .isEqualTo(AskService.NOT_FOUND_ANSWER);
    assertThat(response.citations()).isEmpty();
  }

  // ---------------------------------------------------------------------------------------------
  // end to end: upload, real ingestion and retrieval, ask over HTTP
  // ---------------------------------------------------------------------------------------------

  @Test
  void endToEnd_uploadedDocumentAnswersQuestionWithCitation() throws Exception {
    requireServicesRunning();
    MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).build();
    String token = registerClient(mockMvc);
    uploadAndWaitUntilReady(mockMvc, token, "otters.txt",
        "Annual report of the Zephyrine Lake Otter Sanctuary.\n\n" + FOUNDING + "\n\n"
            + POPULATION + "\n\n" + UNRELATED);

    MvcResult result = mockMvc.perform(post("/knowledgeDrop/ask")
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token)
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"question\":\"When was the otter sanctuary founded?\"}"))
        .andReturn();
    String body = result.getResponse().getContentAsString();

    assertThat(result.getResponse().getStatus()).as("ask response: %s", body).isEqualTo(200);
    assertThat((String) JsonPath.read(body, "$.answer")).contains("1987");
    List<String> filenames = JsonPath.read(body, "$.citations[*].filename");
    assertThat(filenames).as("ask response: %s", body).isNotEmpty().containsOnly("otters.txt");
  }

  // ---------------------------------------------------------------------------------------------
  // helpers
  // ---------------------------------------------------------------------------------------------

  /** Makes retrieval return these texts in this order, each as its own document. */
  private Map<String, Citation> givenExcerpts(String... texts) {
    List<RankedChunk> chunks = new ArrayList<>();
    Map<UUID, String> names = new HashMap<>();
    Map<String, Citation> citations = new HashMap<>();
    for (int i = 0; i < texts.length; i++) {
      UUID documentId = UUID.randomUUID();
      String name = "excerpt-" + (i + 1) + ".txt";
      chunks.add(new RankedChunk(documentId + ":0", documentId, 1, texts[i], i + 1, 1.0 / (i + 1)));
      names.put(documentId, name);
      citations.put(texts[i], new Citation(documentId, name, 1, texts[i]));
    }
    when(retrieval.hybrid(eq(owner), anyString(), anyInt())).thenReturn(chunks);
    when(retrieval.readyDocumentNames(eq(owner), any()))
        .thenReturn(names);
    return citations;
  }

  private AskResponse ask(String question) {
    return service.ask(client, new AskRequest(question, null));
  }

  private void requireServicesRunning() {
    try {
      if (!elasticsearch.ping().value()) {
        fail("Elasticsearch is not running. Start it with: docker compose up -d");
      }
    } catch (Exception e) {
      fail("Elasticsearch is not running. Start it with: docker compose up -d", e);
    }
    try {
      embeddings.embed("ping");
    } catch (RuntimeException e) {
      fail("Embedding service is not running. Start it with: docker compose up -d", e);
    }
  }

  private static String registerClient(MockMvc mockMvc) throws Exception {
    MvcResult result = mockMvc.perform(post("/knowledgeDrop/client/register")
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"name\":\"ask-live-" + UUID.randomUUID() + "\"}"))
        .andExpect(status().isCreated())
        .andReturn();
    return JsonPath.read(result.getResponse().getContentAsString(), "$.clientToken");
  }

  /** Uploads a text file through the API and waits for background ingestion to finish. */
  private void uploadAndWaitUntilReady(MockMvc mockMvc, String token, String fileName, String text)
      throws Exception {
    MockMultipartFile file = new MockMultipartFile(
        "file", fileName, MediaType.TEXT_PLAIN_VALUE, text.getBytes(StandardCharsets.UTF_8));
    MvcResult result = mockMvc.perform(multipart("/knowledgeDrop/document/create")
            .file(file)
            .header(HttpHeaders.AUTHORIZATION, "Bearer " + token))
        .andExpect(status().is2xxSuccessful())
        .andReturn();
    UUID documentId =
        UUID.fromString(JsonPath.read(result.getResponse().getContentAsString(), "$.documentId"));
    uploaded.add(documentId);

    Instant deadline = Instant.now().plus(INGEST_TIMEOUT);
    while (Instant.now().isBefore(deadline)) {
      DocumentRecord record = documentRepository.findById(documentId).orElseThrow();
      if (record.getStatus() == DocumentStatus.READY) {
        return;
      }
      if (record.getStatus() == DocumentStatus.FAILED) {
        fail("Ingestion failed: " + record.getFailureReason());
      }
      Thread.sleep(500);
    }
    fail("Document was not ready within " + INGEST_TIMEOUT);
  }
}
