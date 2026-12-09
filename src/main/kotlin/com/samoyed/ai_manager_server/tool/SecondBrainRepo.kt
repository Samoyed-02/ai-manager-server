package com.samoyed.ai_manager_server.tool

import org.springframework.beans.factory.annotation.Value
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.core.ParameterizedTypeReference
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.stereotype.Component
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import org.springframework.web.client.RestClientResponseException
import java.time.Duration

/** GitHub을 못 읽었다. 메시지에 토큰·응답 본문을 넣지 않는다 */
class SecondBrainException(message: String) : RuntimeException(message)

/** second-brain 저장소를 GitHub Contents API로 읽는다. 읽기 전용, 토큰이 설정됐을 때만 등록된다 */
@Component
@ConditionalOnProperty("app.second-brain.token")
class SecondBrainRepo(
    @Value("\${app.second-brain.repo:Samoyed-02/second-brain}") repo: String,
    @Value("\${app.second-brain.token}") token: String,
    // Boot 4는 RestClient.Builder 빈을 만들지 않는다(spring-boot-restclient 없음). 테스트만 목 서버를 묶은 빌더를 넘긴다
    builder: RestClient.Builder = RestClient.builder().requestFactory(timeouts()),
) {
    private val client = builder
        .baseUrl("https://api.github.com/repos/$repo")
        .defaultHeader("Authorization", "Bearer $token")
        .defaultHeader("X-GitHub-Api-Version", "2022-11-28")
        .build()

    // 경로는 서버 상수와 GitHub 목록에서만 온다. URI 템플릿은 / 를 %2F로 바꿔 버려 문자열로 붙인다
    /** dir 바로 아래 .md 파일 경로, 이름순. 폴더가 없으면 빈 목록 */
    fun listMarkdown(dir: String): List<String> {
        val entries = call {
            client.get().uri("/contents/$dir").retrieve().body(object : ParameterizedTypeReference<List<Map<String, Any?>>>() {})
        } ?: return if (repoVisible()) emptyList() else throw SecondBrainException("second-brain 저장소를 못 찾았어. 토큰 권한을 확인해 (HTTP 404)")
        return entries.filter { it["type"] == "file" && (it["path"] as? String)?.endsWith(".md") == true }
            .map { it["path"] as String }
            .sorted()
    }

    /** 파일 원문. 없으면 null */
    fun read(path: String): String? = call {
        client.get().uri("/contents/$path").header("Accept", "application/vnd.github.raw+json").retrieve().body(String::class.java)
    }

    /** 비공개 저장소에 권한이 없으면 GitHub은 모든 경로에 404를 준다. 폴더 404일 때만 저장소 자체가 보이는지 확인한다 */
    private fun repoVisible(): Boolean = call { client.get().uri("").retrieve().toBodilessEntity() } != null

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

/** 통화 중 GitHub이 멈춰도 도구 호출이 오래 붙잡히지 않게 */
private fun timeouts() = SimpleClientHttpRequestFactory().apply {
    setConnectTimeout(Duration.ofSeconds(3))
    setReadTimeout(Duration.ofSeconds(5))
}
