package com.samoyed.ai_manager_server.tool

import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.core.ParameterizedTypeReference
import org.springframework.stereotype.Component
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException

/** GitHub을 못 읽었다. 메시지에 토큰·응답 본문을 넣지 않는다 */
class SecondBrainException(message: String) : RuntimeException(message)

/** second-brain 저장소를 GitHub Contents API로 읽는다. 읽기 전용, 토큰이 설정됐을 때만 등록된다 */
@Component
@ConditionalOnProperty("app.second-brain.token")
class SecondBrainRepo(
    builder: RestClient.Builder,
    @Value("\${app.second-brain.repo:Samoyed-02/second-brain}") repo: String,
    @Value("\${app.second-brain.token}") token: String,
) {
    private val client = builder
        .baseUrl("https://api.github.com/repos/$repo/contents")
        .defaultHeader("Authorization", "Bearer $token")
        .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
        .build()

    // 경로는 서버 상수와 GitHub 목록에서만 온다. URI 템플릿은 / 를 %2F로 바꿔 버려 문자열로 붙인다
    /** dir 바로 아래 .md 파일 경로, 이름순. 폴더가 없으면 빈 목록 */
    fun listMarkdown(dir: String): List<String> {
        val entries = call {
            client.get().uri("/$dir").retrieve().body(object : ParameterizedTypeReference<List<Map<String, Any?>>>() {})
        } ?: return emptyList()
        return entries.filter { it["type"] == "file" && (it["path"] as? String)?.endsWith(".md") == true }
            .map { it["path"] as String }
            .sorted()
    }

    /** 파일 원문. 없으면 null */
    fun read(path: String): String? = call {
        client.get().uri("/$path").header("Accept", "application/vnd.github.raw+json").retrieve().body(String::class.java)
    }

    private fun <T> call(request: () -> T?): T? = try {
        request()
    } catch (e: HttpClientErrorException.NotFound) {
        null
    } catch (e: RestClientResponseException) {
        throw SecondBrainException("second-brain을 못 읽었어 (HTTP ${e.statusCode.value()})")
    } catch (e: RestClientException) {
        throw SecondBrainException("second-brain을 못 읽었어 (network)")
    }
}
