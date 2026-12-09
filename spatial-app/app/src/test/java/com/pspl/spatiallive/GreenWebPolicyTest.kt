package com.pspl.spatiallive

import com.pspl.spatiallive.content.greenWebContentSecurityPolicy
import com.pspl.spatiallive.content.officialCubismCoreUrl
import org.junit.Assert.assertEquals
import org.junit.Test

class GreenWebPolicyTest {
    @Test
    fun allowsTheOfficialCubismCoreScriptAndKeepsConnectionsLocal() {
        val directives = greenWebContentSecurityPolicy.split(';').associate { directive ->
            val tokens = directive.trim().split(' ')
            tokens.first() to tokens.drop(1)
        }
        assertEquals(
            listOf("'self'", "'unsafe-inline'", "'unsafe-eval'", officialCubismCoreUrl),
            directives["script-src"],
        )
        assertEquals(listOf("'self'", "blob:", "data:"), directives["connect-src"])
    }
}
