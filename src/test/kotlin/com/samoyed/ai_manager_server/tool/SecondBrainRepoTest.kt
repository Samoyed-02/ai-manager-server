package com.samoyed.ai_manager_server.tool

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.http.HttpMethod
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath
import org.springframework.test.web.client.match.MockRestRequestMatchers.method
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient

class SecondBrainRepoTest {

    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val repo = SecondBrainRepo("o/r", "t0ken", builder)

    private fun expectQuery(expr: String, response: String) =
        server.expect(requestTo("https://api.github.com/graphql"))
            .andExpect(method(HttpMethod.POST))
            .andExpect(jsonPath("$.variables.owner").value("o"))
            .andExpect(jsonPath("$.variables.name").value("r"))
            .andExpect(jsonPath("$.variables.expr").value(expr))
            .andRespond(withSuccess(response, MediaType.APPLICATION_JSON))

    @Test
    fun `폴더는 요청 한 번에 md 파일 원문을 경로순으로 준다`() {
        server.expect(requestTo("https://api.github.com/graphql"))
            .andExpect(header("Authorization", "Bearer t0ken"))
            .andExpect(jsonPath("$.variables.expr").value("HEAD:career/jobs"))
            .andRespond(
                withSuccess(
                    """{"data":{"repository":{"object":{"entries":[
                       {"path":"career/jobs/b.md","type":"blob","object":{"text":"B"}},
                       {"path":"career/jobs/a.md","type":"blob","object":{"text":"A"}},
                       {"path":"career/jobs/logo.png","type":"blob","object":{"text":null}},
                       {"path":"career/jobs/old","type":"tree","object":{}}]}}}}""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        assertEquals(listOf("career/jobs/a.md" to "A", "career/jobs/b.md" to "B"), repo.readDir("career/jobs").toList())
        server.verify()
    }

    @Test
    fun `폴더가 없으면 빈 결과`() {
        expectQuery("HEAD:career/jobs", """{"data":{"repository":{"object":null}}}""")

        assertTrue(repo.readDir("career/jobs").isEmpty())
    }

    @Test
    fun `파일 하나를 읽는다`() {
        expectQuery("HEAD:daily/2026-12-09.md", """{"data":{"repository":{"object":{"text":"# hi"}}}}""")

        assertEquals("# hi", repo.read("daily/2026-12-09.md"))
    }

    @Test
    fun `없는 파일은 null`() {
        expectQuery("HEAD:daily/2026-12-09.md", """{"data":{"repository":{"object":null}}}""")

        assertNull(repo.read("daily/2026-12-09.md"))
    }

    @Test
    fun `토큰이 저장소를 못 보면 오류`() {
        // 권한이 없으면 GitHub GraphQL은 200에 repository null과 NOT_FOUND 오류를 준다
        expectQuery(
            "HEAD:goals",
            """{"data":{"repository":null},"errors":[{"type":"NOT_FOUND","message":"Could not resolve to a Repository with the name 'o/r'."}]}""",
        )

        val e = assertThrows<SecondBrainException> { repo.readDir("goals") }
        assertTrue(e.message!!.contains("토큰 권한"))
    }

    @Test
    fun `GraphQL 오류도 예외로`() {
        expectQuery("HEAD:goals", """{"errors":[{"message":"Something went wrong"}]}""")

        assertThrows<SecondBrainException> { repo.readDir("goals") }
    }

    @Test
    fun `인증 실패는 토큰 없이 예외`() {
        server.expect(requestTo("https://api.github.com/graphql")).andRespond(withStatus(HttpStatus.UNAUTHORIZED).body("Bad credentials t0ken"))

        val e = assertThrows<SecondBrainException> { repo.readDir("goals") }
        assertTrue(e.message!!.contains("401"))
        assertFalse(e.message!!.contains("t0ken"))
    }
}
