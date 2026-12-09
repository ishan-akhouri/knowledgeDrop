package dev.coms4156.knowledgedrop.api;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import dev.coms4156.knowledgedrop.model.ClientRecord;
import dev.coms4156.knowledgedrop.model.DocumentRecord;
import dev.coms4156.knowledgedrop.repository.ClientRepository;
import dev.coms4156.knowledgedrop.repository.DocumentRepository;
import dev.coms4156.knowledgedrop.retrieval.EmbeddingClient;
import dev.coms4156.knowledgedrop.retrieval.KeywordIndex;
import dev.coms4156.knowledgedrop.retrieval.LlmClient;
import dev.coms4156.knowledgedrop.retrieval.RankedChunk;
import dev.coms4156.knowledgedrop.retrieval.VectorStore;
import dev.coms4156.knowledgedrop.security.TokenUtils;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

/** POST /knowledgeDrop/ask through the real controller, services, and H2 document records. */
@SpringBootTest
@ActiveProfiles("test")
class AskControllerTest {
  private static final String QUESTION = "What is the capital of France?";
  private static final String NOT_FOUND = "The answer was not found in your documents.";

  @Autowired private WebApplicationContext context;
  @Autowired private ClientRepository clients;
  @Autowired private DocumentRepository documents;
  @MockitoBean private EmbeddingClient embeddings;
  @MockitoBean private VectorStore vectors;
  @MockitoBean private KeywordIndex keywords;
  @MockitoBean private LlmClient llm;

  private MockMvc mvc;
  private UUID owner;
  private String token;

  @BeforeEach
  void setUp() {
    mvc = MockMvcBuilders.webAppContextSetup(context).build();
    token = UUID.randomUUID().toString();
    owner = clients.save(new ClientRecord("ask-test", TokenUtils.hash(token))).getId();
    when(embeddings.embed(QUESTION)).thenReturn(new float[] {1, 0});
  }

  @Test
  void returnsAnswerWithCitationsForChunksTheAnswerCites() throws Exception {
    DocumentRecord france = document(owner, "france.pdf", "ready");
    DocumentRecord spain = document(owner, "spain.txt", "ready");
    RankedChunk paris = chunk(france, 4, "Paris is the capital of France.");
    RankedChunk madrid = chunk(spain, 0, "Madrid is the capital of Spain.");
    when(vectors.search(eq(owner), any(), eq(50))).thenReturn(List.of(paris, madrid));
    when(keywords.search(owner, QUESTION, 50)).thenReturn(List.of(paris, madrid));
    when(llm.complete(anyString(), anyString())).thenReturn("The capital is Paris [1].");

    ask("{\"question\":\"" + QUESTION + "\"}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.answer").value("The capital is Paris [1]."))
        .andExpect(jsonPath("$.citations.length()").value(1))
        .andExpect(jsonPath("$.citations[0].documentId").value(france.getId().toString()))
        .andExpect(jsonPath("$.citations[0].filename").value("france.pdf"))
        .andExpect(jsonPath("$.citations[0].page").value(4))
        .andExpect(jsonPath("$.citations[0].snippet").value("Paris is the capital of France."));
    verify(llm).complete(anyString(), argThat(prompt -> prompt.contains("Question: " + QUESTION)
        && prompt.contains("[1] france.pdf, page 4\nParis is the capital of France.")
        && prompt.contains("[2] spain.txt\nMadrid is the capital of Spain.")));
  }

  @Test
  void citesOnlyReadyOwnedDocumentsAndOmitsPageWhenUnknown() throws Exception {
    DocumentRecord ready = document(owner, "notes.txt", "ready");
    List<RankedChunk> hits = List.of(
        chunk(document(UUID.randomUUID(), "foreign.txt", "ready"), 1, "someone else's"),
        chunk(document(owner, "gone.txt", "deleted"), 1, "deleted text"),
        chunk(ready, 0, "Paris."));
    when(vectors.search(eq(owner), any(), eq(50))).thenReturn(hits);
    when(keywords.search(owner, QUESTION, 50)).thenReturn(hits);
    when(llm.complete(anyString(), anyString())).thenReturn("Paris [1].");

    ask("{\"question\":\"" + QUESTION + "\",\"k\":3}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.citations.length()").value(1))
        .andExpect(jsonPath("$.citations[0].filename").value("notes.txt"))
        .andExpect(jsonPath("$.citations[0].page").value(nullValue()));
  }

  @Test
  void nothingRetrievedReturnsNotFoundStatementWith200WithoutCallingLlm() throws Exception {
    document(owner, "unrelated.txt", "ready");
    when(vectors.search(eq(owner), any(), eq(50))).thenReturn(List.of());
    when(keywords.search(owner, QUESTION, 50)).thenReturn(List.of());

    ask("{\"question\":\"" + QUESTION + "\"}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.answer").value(NOT_FOUND))
        .andExpect(jsonPath("$.citations.length()").value(0));
    verifyNoInteractions(llm);
  }

  @Test
  void llmFindingNoAnswerInContextReturnsNotFoundStatementWith200() throws Exception {
    RankedChunk hit = chunk(document(owner, "recipes.txt", "ready"), 0, "Add two eggs.");
    when(vectors.search(eq(owner), any(), eq(50))).thenReturn(List.of(hit));
    when(keywords.search(owner, QUESTION, 50)).thenReturn(List.of(hit));
    when(llm.complete(anyString(), anyString())).thenReturn(NOT_FOUND);

    ask("{\"question\":\"" + QUESTION + "\"}")
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.answer").value(NOT_FOUND))
        .andExpect(jsonPath("$.citations.length()").value(0));
  }

  @Test
  void clientHasNoReadyDocumentsReturns409WithReason() throws Exception {
    document(owner, "pending.txt", "processing");
    document(owner, "broken.txt", "failed");
    document(owner, "removed.txt", "deleted");
    document(UUID.randomUUID(), "foreign.txt", "ready");

    ask("{\"question\":\"" + QUESTION + "\"}")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.reason").value(containsString("No ready documents")));
    verifyNoInteractions(embeddings, vectors, keywords, llm);
  }

  @Test
  void invalidLimitReturns400() throws Exception {
    ask("{\"question\":\"" + QUESTION + "\",\"k\":0}").andExpect(status().isBadRequest());
    verifyNoInteractions(embeddings, vectors, keywords, llm);
  }

  private ResultActions ask(String body) throws Exception {
    return mvc.perform(post("/knowledgeDrop/ask").header("Authorization", "Bearer " + token)
        .contentType(MediaType.APPLICATION_JSON).content(body));
  }

  private DocumentRecord document(UUID clientId, String name, String state) {
    DocumentRecord record = new DocumentRecord(clientId, name, "text/plain", 1, "0".repeat(40));
    if (state.equals("ready") || state.equals("deleted")) {
      record.markReady();
    } else if (state.equals("failed")) {
      record.markFailed("test failure");
    }
    if (state.equals("deleted")) {
      record.setDeletedAt(Instant.now());
    }
    return documents.save(record);
  }

  private RankedChunk chunk(DocumentRecord document, int page, String text) {
    return new RankedChunk(UUID.randomUUID().toString(), document.getId(), page, text, 1, 0.9);
  }
}
