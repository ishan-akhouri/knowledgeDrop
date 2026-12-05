package dev.coms4156.knowledgedrop.service;

import dev.coms4156.knowledgedrop.api.dto.AskRequest;
import dev.coms4156.knowledgedrop.api.dto.AskResponse;
import dev.coms4156.knowledgedrop.api.dto.Citation;
import dev.coms4156.knowledgedrop.api.dto.SimilarityRequest;
import dev.coms4156.knowledgedrop.api.dto.SimilarityResponse;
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
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;

/** Question answering (ask) and document similarity. */
@Service
public class AskService {

  static final String NOT_FOUND_ANSWER = "The answer was not found in your documents.";
  private static final int MAX_K = 10000;

  /** System prompt for answering a question from the retrieved excerpts only. */
  static final String SYSTEM_PROMPT =
      "You are a careful assistant answering a question using only the numbered excerpts from "
          + "the user's documents given in the context. Each excerpt starts with its number in "
          + "square brackets, followed by the source filename and page when known. Use only "
          + "information in those excerpts; do not use outside knowledge or make assumptions. "
          + "Cite every excerpt you rely on by its number in square brackets, for example [1] or "
          + "[2][3], right after the statement it supports. Answer concisely in plain prose with "
          + "no preamble. If the excerpts do not contain the answer, reply with exactly: "
          + NOT_FOUND_ANSWER;

  private static final Pattern CITATION_MARKER = Pattern.compile("\\[(\\d+)]");

  private final RetrievalService retrieval;
  private final LlmClient llmClient;
  private final int defaultK;

  /**
   * Creates the service.
   *
   * @param retrieval shared retrieval orchestration
   * @param llmClient the chat/completion model that writes answers from retrieved context
   * @param properties default result count
   */
  public AskService(
      RetrievalService retrieval, LlmClient llmClient, KnowledgeDropProperties properties) {
    this.retrieval = retrieval;
    this.llmClient = llmClient;
    this.defaultK = properties.retrieval().defaultK();
  }

  /**
   * Answers a question using only the caller's documents, with citations.
   *
   * @param client the authenticated caller
   * @param request the question and optional K
   * @return the answer and its citations
   */
  public AskResponse ask(ClientRecord client, AskRequest request) {
    if (request.question() == null || request.question().isBlank()) {
      throw ApiException.badRequest("question must not be blank");
    }
    int k = request.k() == null ? defaultK : request.k();
    if (k < 1) {
      throw ApiException.badRequest("k must be greater than or equal to 1");
    }
    if (k > MAX_K) {
      throw ApiException.badRequest("k must be less than or equal to " + MAX_K);
    }
    if (!retrieval.hasReadyDocuments(client.getId())) {
      throw ApiException.conflict(
          "No ready documents to answer from; upload a document and wait until it is ready");
    }

    List<Citation> citations = retrieveTopK(client.getId(), request.question(), k);
    if (citations.isEmpty()) {
      return new AskResponse(NOT_FOUND_ANSWER, List.of());
    }

    String answer = llmClient.complete(SYSTEM_PROMPT, userPrompt(request.question(), citations));
    if (answer == null || answer.isBlank() || answer.strip().startsWith(NOT_FOUND_ANSWER)) {
      return new AskResponse(NOT_FOUND_ANSWER, List.of());
    }
    return withCitedSources(answer.strip(), citations);
  }

  /**
   * Builds the user prompt: the question, then each retrieved excerpt numbered from 1.
   *
   * @param question the caller's question
   * @param citations retrieved excerpts, best match first
   * @return the prompt text sent with {@link #SYSTEM_PROMPT}
   */
  static String userPrompt(String question, List<Citation> citations) {
    StringBuilder prompt = new StringBuilder("Question: ").append(question.strip())
        .append("\n\nContext:\n");
    for (int i = 0; i < citations.size(); i++) {
      Citation citation = citations.get(i);
      prompt.append("\n[").append(i + 1).append("] ").append(citation.filename());
      if (citation.page() != null) {
        prompt.append(", page ").append(citation.page());
      }
      prompt.append('\n').append(citation.snippet()).append('\n');
    }
    return prompt.toString();
  }

  /**
   * Keeps the citations the answer refers to by number, in their original order, and renumbers
   * the answer's markers to match their positions in the returned list. For example, if the answer
   * cites {@code [1]} and {@code [5]}, two citations are returned and {@code [5]} becomes
   * {@code [2]}, so the text and the citation list always agree.
   *
   * <p>If the answer has no valid markers, all retrieved citations are kept so the caller can
   * still see the context the answer came from; the numbering is then already consistent. Markers
   * outside the retrieved range are left as they are.
   *
   * @param answer the LLM's answer, numbered against the prompt's excerpts
   * @param retrieved the excerpts sent to the LLM, in prompt order
   * @return the answer with renumbered markers and the cited excerpts
   */
  static AskResponse withCitedSources(String answer, List<Citation> retrieved) {
    Set<Integer> used = new TreeSet<>();
    Matcher matcher = CITATION_MARKER.matcher(answer);
    while (matcher.find()) {
      int number = markerNumber(matcher.group(1), retrieved.size());
      if (number > 0) {
        used.add(number);
      }
    }
    if (used.isEmpty()) {
      return new AskResponse(answer, retrieved);
    }
    Map<Integer, Integer> renumbered = new HashMap<>();
    List<Citation> cited = new ArrayList<>();
    for (int number : used) {
      cited.add(retrieved.get(number - 1));
      renumbered.put(number, cited.size());
    }
    String text = CITATION_MARKER.matcher(answer).replaceAll(marker -> {
      int number = markerNumber(marker.group(1), retrieved.size());
      return number > 0
          ? "[" + renumbered.get(number) + "]" : Matcher.quoteReplacement(marker.group());
    });
    return new AskResponse(text, List.copyOf(cited));
  }

  /** Returns the marker's excerpt number, or 0 if it does not name one of the excerpts. */
  private static int markerNumber(String digits, int excerptCount) {
    if (digits.length() > 6) {
      return 0;
    }
    int number = Integer.parseInt(digits);
    return number >= 1 && number <= excerptCount ? number : 0;
  }

  /**
   * Runs top-K hybrid retrieval (kNN vector search + BM25, merged with RRF) over the caller's
   * ready documents.
   *
   * @param clientId the authenticated owner
   * @param question the question to embed and search with
   * @param k how many chunks to return
   * @return one citation per retrieved chunk, best match first
   */
  List<Citation> retrieveTopK(UUID clientId, String question, int k) {
    List<RankedChunk> chunks = retrieval.hybrid(clientId, question, k);
    if (chunks.isEmpty()) {
      return List.of();
    }
    Set<UUID> ids = chunks.stream().map(RankedChunk::documentId).collect(Collectors.toSet());
    Map<UUID, String> names = retrieval.readyDocumentNames(clientId, ids);
    return chunks.stream()
        .filter(chunk -> names.containsKey(chunk.documentId()))
        .map(chunk -> new Citation(chunk.documentId(), names.get(chunk.documentId()),
            chunk.page() > 0 ? chunk.page() : null, chunk.text()))
        .toList();
  }

  /**
   * Ranks the caller's stored documents by similarity to the given text.
   *
   * @param client the authenticated caller
   * @param request the text to compare and optional K
   * @return the top K stored documents with scores and best-matching snippets
   */
  public SimilarityResponse similarity(ClientRecord client, SimilarityRequest request) {
    if (request.text() == null || request.text().isBlank()) {
      throw ApiException.badRequest("text must not be blank");
    }
    int k = request.k() == null ? defaultK : request.k();
    if (k < 1) {
      throw ApiException.badRequest("k must be greater than or equal to 1");
    }
    if (k > 10000) {
      throw ApiException.badRequest("k must be less than or equal to 10000");
    }
    String mode = request.mode() == null ? "vector" : request.mode();
    if (!java.util.Set.of("vector", "keyword", "hybrid").contains(mode)) {
      throw ApiException.badRequest("mode must be one of: vector, keyword, hybrid");
    }
    return new SimilarityResponse(retrieval.similarity(client.getId(), request.text(), k, mode));
  }
}
