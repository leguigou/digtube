package fr.digtube

import org.junit.Assert.assertEquals
import org.junit.Test

class RequestsTest {
    /** Deux demandes au même code : la réponse de l’une (import, image…) était traitée comme celle de l’autre. */
    @Test fun everyRequestHasItsOwnCode() {
        val codes = Requests::class.java.fields.filter { it.type == Int::class.java }.map { it.getInt(null) }
        assertEquals(10, codes.size)
        assertEquals(codes, codes.distinct())
    }
}
