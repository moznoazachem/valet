package app.valet.assistant.actions

import org.junit.Assert.assertEquals
import org.junit.Test

class DeepSeekWebTest {
    /** Ответ Search API как в документации: у одного результата есть резюме, у другого только описание; без адреса — пропускается. */
    @Test fun parsesResults() {
        val body = """
            {"type":"text","results":[
              {"rerank_score":2.4,"title":"DeepSeek V4 released","url":"https://example.com/deepseek-v4","snippet":"Short.","summary":"DeepSeek has released the V4 model.","site_name":"Example News","date":"2026-06-01T08:00:00+08:00","authority":3},
              {"title":"Only a snippet","url":"https://example.org/news","snippet":"Snippet only.","summary":"","authority":1},
              {"title":"No address","snippet":"x"}
            ]}
        """.trimIndent()
        assertEquals(listOf(
            Web.Hit("DeepSeek V4 released", "https://example.com/deepseek-v4", "DeepSeek has released the V4 model."),
            Web.Hit("Only a snippet", "https://example.org/news", "Snippet only."),
        ), DeepSeekWeb.parseHits(body))
    }

    @Test fun emptyAndBrokenAnswersAreEmpty() {
        assertEquals(emptyList<Web.Hit>(), DeepSeekWeb.parseHits("""{"type":"text","results":[]}"""))
        assertEquals(emptyList<Web.Hit>(), DeepSeekWeb.parseHits("not json"))
        assertEquals("", DeepSeekWeb.parsePage("not json"))
    }

    /** Fetch API: заголовок — заголовком Markdown, дальше текст страницы; длинная страница обрезана до PAGE_CHARS. */
    @Test fun pageIsMarkdownWithTitle() {
        assertEquals("# Example article\n\nArticle content.", DeepSeekWeb.parsePage("""{"title":"Example article","content":"Article content."}"""))
        assertEquals("Just text", DeepSeekWeb.parsePage("""{"title":"","content":"Just text"}"""))
        assertEquals(Web.PAGE_CHARS, DeepSeekWeb.parsePage("""{"title":"t","content":"${"x".repeat(10_000)}"}""").length)
    }
}
