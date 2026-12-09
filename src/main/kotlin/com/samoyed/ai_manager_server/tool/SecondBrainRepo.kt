package com.samoyed.ai_manager_server.tool

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.ObjectMapper
import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.http.MediaType
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import java.time.Duration
import java.util.SortedMap

/** GitHub을 못 읽었다. 메시지에 토큰·응답 본문을 넣지 않는다 */
class SecondBrainException(message: String) : RuntimeException(message)

/** 파일이면 text, 폴더면 파일마다 path·type·text */
private const val QUERY = """
query(${'$'}owner: String!, ${'$'}name: String!, ${'$'}expr: String!) {
  repository(owner: ${'$'}owner, name: ${'$'}name) {
    object(expression: ${'$'}expr) {
      ... on Blob { text }
      ... on Tree { entries { path type object { ... on Blob { text } } } }
    }
  }
}"""

/** second-brain 저장소를 GitHub GraphQL로 읽는다. 폴더 하나를 요청 한 번에 받는다. 읽기 전용, 토큰이 설정됐을 때만 등록된다 */
@Component
@ConditionalOnProperty("app.second-brain.token")
class SecondBrainRepo(
    @Value("\${app.second-brain.repo:Samoyed-02/second-brain}") repo: String,
    @Value("\${app.second-brain.token}") token: String,
    // Boot 4는 RestClient.Builder 빈을 만들지 않는다(spring-boot-restclient 없음). 테스트만 목 서버를 묶은 빌더를 넘긴다
    builder: RestClient.Builder = RestClient.builder().requestFactory(timeouts()),
) {
    private val owner = repo.substringBefore('/')
    private val name = repo.substringAfter('/')
    private val mapper = ObjectMapper()
    private val client = builder
        .baseUrl("https://api.github.com/graphql")
        .defaultHeader("Authorization", "Bearer $token")
        .build()

    /** dir 바로 아래 .md 파일의 경로 → 원문, 경로순. 폴더가 없으면 빈 결과 */
    fun readDir(dir: String): SortedMap<String, String> =
        (fetch("HEAD:$dir")?.get("entries") ?: return sortedMapOf())
            .filter { it["type"].asText() == "blob" && it["path"].asText().endsWith(".md") }
            // 텍스트가 아니거나 너무 큰 파일은 text가 null. 빈 원문으로 넘겨 도구가 건너뛴 목록에 넣게 한다
            .associate { it["path"].asText() to (it["object"]["text"]?.takeUnless { t -> t.isNull }?.asText() ?: "") }
            .toSortedMap()

    /** 파일 원문. 없으면 null */
    fun read(path: String): String? = fetch("HEAD:$path")?.get("text")?.takeUnless { it.isNull }?.asText()

    /** expression이 가리키는 object. 없으면 null */
    private fun fetch(expr: String): JsonNode? {
        val body = try {
            client.post().contentType(MediaType.APPLICATION_JSON)
                .body(mapper.writeValueAsString(mapOf("query" to QUERY, "variables" to mapOf("owner" to owner, "name" to name, "expr" to expr))))
                .retrieve().body(String::class.java)
        } catch (e: RestClientResponseException) {
            throw SecondBrainException("second-brain을 못 읽었어 (HTTP ${e.statusCode.value()})")
        } catch (e: RestClientException) {
            throw SecondBrainException("second-brain을 못 읽었어 (network)")
        }
        val data = mapper.readTree(body.orEmpty()).path("data")
        val repository = data.path("repository")
        if (repository.isMissingNode) throw SecondBrainException("second-brain을 못 읽었어 (GraphQL 오류)")
        // 권한이 없거나 저장소가 없으면 GraphQL은 200에 repository null을 준다
        if (repository.isNull) throw SecondBrainException("second-brain 저장소를 못 찾았어. 토큰 권한을 확인해")
        return repository["object"]?.takeUnless { it.isNull }
    }
}

/** 통화 중 GitHub이 멈춰도 도구 호출이 오래 붙잡히지 않게 */
private fun timeouts() = SimpleClientHttpRequestFactory().apply {
    setConnectTimeout(Duration.ofSeconds(3))
    setReadTimeout(Duration.ofSeconds(5))
}
