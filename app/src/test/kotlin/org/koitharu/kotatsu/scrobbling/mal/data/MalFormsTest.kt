package org.koitharu.kotatsu.scrobbling.mal.data

import okhttp3.FormBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class MalFormsTest {
    private fun FormBody.fields() = (0 until size).associate { name(it) to value(it) }

    @Test fun refreshNeedsBothClientAndRefreshGrant() {
        assertThrows(IllegalStateException::class.java) { malRefreshForm("client", null) }
        assertEquals(mapOf("client_id" to "client", "grant_type" to "refresh_token", "refresh_token" to "test"),
            malRefreshForm("client", "test").fields())
    }

    @Test fun partialRatingDoesNotClearCommentsOrStatus() {
        assertEquals(mapOf("score" to "8"), malRatingForm(7.5f, null, null).build().fields())
        assertEquals(mapOf("score" to "10", "comments" to "", "status" to "reading", "is_rereading" to "true"),
            malRatingForm(11f, "rereading", "").build().fields())
        assertEquals("false", malRatingForm(3f, "completed", null).build().fields()["is_rereading"])
    }

    @Test fun onlyReadingCanBeRereading() {
        val fields = JSONObject().put("is_rereading", true)
        assertEquals("completed", malStatus(fields.put("status", "completed")))
        assertEquals("rereading", malStatus(fields.put("status", "reading")))
    }
}
