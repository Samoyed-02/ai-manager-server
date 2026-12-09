package com.samoyed.ai_manager_server.tool

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.test.web.client.MockRestServiceServer
import org.springframework.test.web.client.match.MockRestRequestMatchers.header
import org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo
import org.springframework.test.web.client.response.MockRestResponseCreators.withStatus
import org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess
import org.springframework.web.client.RestClient

class SecondBrainRepoTest {

    private val builder = RestClient.builder()
    private val server = MockRestServiceServer.bindTo(builder).build()
    private val repo = SecondBrainRepo("o/r", "t0ken", builder)
    private val base = "https://api.github.com/repos/o/r/contents"

    @Test
    fun `목록은 md 파일 경로만 이름순으로 준다`() {
        server.expect(requestTo("$base/goals"))
            .andExpect(header("Authorization", "Bearer t0ken"))
            .andExpect(header("X-GitHub-Api-Version", "2022-11-28"))
            .andRespond(
                withSuccess(
                    """[{"name":"b.md","path":"goals/b.md","type":"file"},{"name":"a.md","path":"goals/a.md","type":"file"},
                       {"name":"img.png","path":"goals/img.png","type":"file"},{"name":"sub","path":"goals/sub","type":"dir"}]""",
                    MediaType.APPLICATION_JSON,
                ),
            )

        assertEquals(listOf("goals/a.md", "goals/b.md"), repo.listMarkdown("goals"))
        server.verify()
    }

    @Test
    fun `폴더가 없으면 빈 목록`() {
        server.expect(requestTo("$base/career/jobs")).andRespond(withStatus(HttpStatus.NOT_FOUND))
        server.expect(requestTo("https://api.github.com/repos/o/r")).andRespond(withSuccess("{}", MediaType.APPLICATION_JSON))

        assertEquals(emptyList<String>(), repo.listMarkdown("career/jobs"))
    }

    @Test
    fun `토큰이 저장소를 못 보면 404도 오류`() {
        // 비공개 저장소에 권한이 없으면 GitHub은 401이 아니라 404를 준다
        server.expect(requestTo("$base/career/jobs")).andRespond(withStatus(HttpStatus.NOT_FOUND))
        server.expect(requestTo("https://api.github.com/repos/o/r")).andRespond(withStatus(HttpStatus.NOT_FOUND))

        val e = assertThrows<SecondBrainException> { repo.listMarkdown("career/jobs") }
        assertTrue(e.message!!.contains("404"))
    }

    @Test
    fun `파일은 raw로 읽는다`() {
        server.expect(requestTo("$base/daily/2026-12-09.md"))
            .andExpect(header("Accept", "application/vnd.github.raw+json"))
            .andRespond(withSuccess("# hi", MediaType.TEXT_PLAIN))

        assertEquals("# hi", repo.read("daily/2026-12-09.md"))
        server.verify()
    }

    @Test
    fun `없는 파일은 null`() {
        server.expect(requestTo("$base/daily/2026-12-09.md")).andRespond(withStatus(HttpStatus.NOT_FOUND))

        assertNull(repo.read("daily/2026-12-09.md"))
    }

    @Test
    fun `인증 실패는 토큰 없이 예외`() {
        server.expect(requestTo("$base/goals")).andRespond(withStatus(HttpStatus.UNAUTHORIZED).body("Bad credentials t0ken"))

        val e = assertThrows<SecondBrainException> { repo.listMarkdown("goals") }
        assertTrue(e.message!!.contains("401"))
        assertFalse(e.message!!.contains("t0ken"))
    }
}
