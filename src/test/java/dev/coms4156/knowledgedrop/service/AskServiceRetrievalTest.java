package dev.coms4156.knowledgedrop.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import dev.coms4156.knowledgedrop.api.dto.AskRequest;
import dev.coms4156.knowledgedrop.api.dto.AskResponse;
import dev.coms4156.knowledgedrop.api.dto.Citation;
import dev.coms4156.knowledgedrop.config.KnowledgeDropProperties;
import dev.coms4156.knowledgedrop.exception.ApiException;
import dev.coms4156.knowledgedrop.model.ClientRecord;
import dev.coms4156.knowledgedrop.retrieval.LlmClient;
import dev.coms4156.knowledgedrop.retrieval.RankedChunk;
import dev.coms4156.knowledgedrop.retrieval.RetrievalService;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;

class AskServiceRetrievalTest {
  private final RetrievalService retrieval = mock(RetrievalService.class);
  private final LlmClient llm = mock(LlmClient.class);
  private final ClientRecord client = new ClientRecord("test", "hash");
  private final AskService service = new AskService(retrieval, llm, new KnowledgeDropProperties(
      null, null, new KnowledgeDropProperties.Retrieval(5, 60, 50), null, null));
  private final UUID owner = UUID.randomUUID();
  private final UUID docA = UUID.randomUUID();
  private final UUID docB = UUID.randomUUID();

  @BeforeEach
  void setOwner() {
    ReflectionTestUtils.setField(client, "id", owner);
    when(retrieval.hasReadyDocuments(owner)).thenReturn(true);
  }

  private void twoChunksFor(String question, int k) {
    when(retrieval.hybrid(owner, question, k)).thenReturn(List.of(
        new RankedChunk(docA + ":0", docA, 3, "first", 1, 0.9),
        new RankedChunk(docB + ":1", docB, 0, "second", 2, 0.7)));
    when(retrieval.readyDocumentNames(owner, Set.of(docA, docB)))
        .thenReturn(Map.of(docA, "a.pdf", docB, "b.txt"));
  }

  @Test
  void sendsSystemPromptAndNumberedContextAndKeepsOnlyCitedChunks() {
    twoChunksFor("what?", 5);
    String expectedPrompt = "Question: what?\n\nContext:\n"
        + "\n[1] a.pdf, page 3\nfirst\n"
        + "\n[2] b.txt\nsecond\n";
    when(llm.complete(AskService.SYSTEM_PROMPT, expectedPrompt))
        .thenReturn("  The answer is second [2].  ");

    AskResponse response = service.ask(client, new AskRequest("what?", null));

    assertThat(response.answer()).isEqualTo("The answer is second [1].");
    assertThat(response.citations()).containsExactly(new Citation(docB, "b.txt", null, "second"));
  }

  @Test
  void keepsAllCitationsInRankOrderWhenAnswerHasNoValidMarkers() {
    twoChunksFor("q", 2);
    when(llm.complete(eq(AskService.SYSTEM_PROMPT), anyString()))
        .thenReturn("An answer [9] [99999999999].");

    AskResponse response = service.ask(client, new AskRequest("q", 2));

    assertThat(response.answer()).isEqualTo("An answer [9] [99999999999].");
    assertThat(response.citations()).containsExactly(
        new Citation(docA, "a.pdf", 3, "first"),
        new Citation(docB, "b.txt", null, "second"));
    verify(retrieval).hybrid(owner, "q", 2);
  }

  @Test
  void renumbersMarkersToMatchReturnedCitations() {
    List<RankedChunk> chunks = new ArrayList<>();
    for (int i = 1; i <= 5; i++) {
      UUID doc = UUID.randomUUID();
      chunks.add(new RankedChunk(doc + ":0", doc, 0, "text " + i, i, 1.0 / i));
    }
    Map<UUID, String> names = new HashMap<>();
    chunks.forEach(chunk -> names.put(chunk.documentId(), "doc.md"));
    when(retrieval.hybrid(owner, "q", 5)).thenReturn(chunks);
    when(retrieval.readyDocumentNames(eq(owner), any())).thenReturn(names);
    // The case seen in the portal: [1] and [5] cited out of 5, plus a repeat and a bad marker.
    when(llm.complete(eq(AskService.SYSTEM_PROMPT), anyString()))
        .thenReturn("Primary pays first [1]. Birthday rule [1][5]. COBRA [5]. Unknown [7].");

    AskResponse response = service.ask(client, new AskRequest("q", null));

    assertThat(response.answer())
        .isEqualTo("Primary pays first [1]. Birthday rule [1][2]. COBRA [2]. Unknown [7].");
    assertThat(response.citations()).extracting(Citation::snippet)
        .containsExactly("text 1", "text 5");
  }

  @Test
  void ordersCitationsByRetrievalRankEvenWhenCitedOutOfOrder() {
    twoChunksFor("q", 5);
    when(llm.complete(eq(AskService.SYSTEM_PROMPT), anyString()))
        .thenReturn("Second fact [2], then first fact [1].");

    AskResponse response = service.ask(client, new AskRequest("q", null));

    assertThat(response.answer()).isEqualTo("Second fact [2], then first fact [1].");
    assertThat(response.citations()).extracting(Citation::snippet)
        .containsExactly("first", "second");
  }

  @Test
  void dropsChunksWhoseDocumentIsNoLongerReady() {
    when(retrieval.hybrid(owner, "q", 5)).thenReturn(List.of(
        new RankedChunk(docB + ":0", docB, 1, "stale", 1, 0.9),
        new RankedChunk(docA + ":0", docA, 1, "kept", 2, 0.8)));
    when(retrieval.readyDocumentNames(owner, Set.of(docA, docB)))
        .thenReturn(Map.of(docA, "r.pdf"));
    when(llm.complete(eq(AskService.SYSTEM_PROMPT), anyString())).thenReturn("Yes [1].");

    assertThat(service.ask(client, new AskRequest("q", null)).citations())
        .containsExactly(new Citation(docA, "r.pdf", 1, "kept"));
  }

  @Test
  void returnsNotFoundWithoutCallingLlmWhenNothingRetrieved() {
    when(retrieval.hybrid(owner, "q", 5)).thenReturn(List.of());

    AskResponse response = service.ask(client, new AskRequest("q", null));

    assertThat(response.answer()).isEqualTo(AskService.NOT_FOUND_ANSWER);
    assertThat(response.citations()).isEmpty();
    verifyNoInteractions(llm);
  }

  @Test
  void returnsNotFoundWithoutCitationsWhenLlmSaysContextLacksAnswer() {
    twoChunksFor("q", 5);
    when(llm.complete(eq(AskService.SYSTEM_PROMPT), anyString()))
        .thenReturn(AskService.NOT_FOUND_ANSWER + "\n");

    AskResponse response = service.ask(client, new AskRequest("q", null));

    assertThat(response.answer()).isEqualTo(AskService.NOT_FOUND_ANSWER);
    assertThat(response.citations()).isEmpty();
  }

  @Test
  void rejectsWithConflictWhenClientHasNoReadyDocuments() {
    when(retrieval.hasReadyDocuments(owner)).thenReturn(false);

    assertThatThrownBy(() -> service.ask(client, new AskRequest("q", null)))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getStatus()).isEqualTo(HttpStatus.CONFLICT))
        .hasMessageContaining("No ready documents");
    verify(retrieval, never()).hybrid(any(), anyString(), anyInt());
    verifyNoInteractions(llm);
  }

  @Test
  void rejectsInvalidInputsWithoutRetrieval() {
    // AI-expanded by OpenAI Codex: missing, empty and blank share the rejection partition.
    for (String question : new String[] {null, "", " "}) {
      assertThatThrownBy(() -> service.ask(client, new AskRequest(question, null)))
          .isInstanceOf(ApiException.class).hasMessage("question must not be blank");
    }
    assertThatThrownBy(() -> service.ask(client, new AskRequest("q", 0)))
        .isInstanceOf(ApiException.class).hasMessageContaining("k must be greater");
    assertThatThrownBy(() -> service.ask(client, new AskRequest("q", 10001)))
        .isInstanceOf(ApiException.class).hasMessageContaining("k must be less");
    verifyNoInteractions(retrieval, llm);
  }

  // AI-generated by OpenAI Codex: consolidated model-output regression cases.
  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" \t\n"})
  void emptyModelOutputReturnsNotFoundWithoutCitations(String output) {
    when(retrieval.hasReadyDocuments(owner)).thenReturn(true);
    when(retrieval.hybrid(owner, "question", 1)).thenReturn(List.of(
        new RankedChunk("chunk", docA, 1, "source text", 1, 1.0)));
    when(retrieval.readyDocumentNames(owner, Set.of(docA)))
        .thenReturn(Map.of(docA, "source.txt"));
    when(llm.complete(anyString(), anyString())).thenReturn(output);

    AskResponse response = service.ask(client, new AskRequest("question", 1));

    assertThat(response.answer()).isEqualTo(AskService.NOT_FOUND_ANSWER);
    assertThat(response.citations()).isEmpty();
  }

  @Test
  void zeroAndOversizedCitationMarkersDoNotCorruptValidCitationNumbering() {
    Citation first = new Citation(docA, "source.txt", null, "first");
    Citation second = new Citation(docA, "source.txt", null, "second");

    AskResponse response = AskService.withCitedSources(
        "Fact [2]; invalid [0] and [999999999999].", List.of(first, second));

    assertThat(response.answer()).isEqualTo("Fact [1]; invalid [0] and [999999999999].");
    assertThat(response.citations()).containsExactly(second);
  }
}
