package gh.shizkmoon.yawworld.data.api

import gh.shizkmoon.yawworld.data.model.entity.BaseUserInfoEntity
import gh.shizkmoon.yawworld.data.model.entity.UserInfo
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * The point of [EntityCodec] is that a broken payload is an error, never an object full of
 * defaults. These tests pin exactly that, plus the nested-path message.
 */
class EntityCodecTest {
    private val endpoint = "api/v70390/user/info"

    @Test
    fun decodesAPlainObject() {
        val user = EntityCodec.decodeObject(
            JsonParser.parseString("""{"uid": 7, "nickname": "阿七"}"""),
            UserInfo::class.java,
            endpoint,
        )

        assertEquals("7", user.uid)
        assertEquals("阿七", user.nickname)
    }

    @Test
    fun missingDataIsAnErrorNotEmptyUser() {
        try {
            EntityCodec.decodeObject(null, UserInfo::class.java, endpoint)
            fail("expected ApiException")
        } catch (error: ApiException) {
            assertTrue(error.message!!.contains(endpoint))
            assertTrue(error.message!!.contains("缺失"))
        }
    }

    @Test
    fun scalarDataIsAnErrorNamingTheActualShape() {
        try {
            EntityCodec.decodeObject(JsonParser.parseString("\"ok\""), UserInfo::class.java, endpoint)
            fail("expected ApiException")
        } catch (error: ApiException) {
            assertTrue(error.message!!.contains("不是 JSON 对象"))
        }
    }

    @Test
    fun wrongFieldTypeFailsInsteadOfBeingCoerced() {
        try {
            EntityCodec.decodeObject(
                JsonParser.parseString("""{"enrollmentYear": "不是数字"}"""),
                UserInfo::class.java,
                endpoint,
            )
            fail("expected ApiException")
        } catch (error: ApiException) {
            assertTrue(error.message!!.contains("UserInfo"))
        }
    }

    @Test
    fun nestedLookupNamesTheMissingPath() {
        val root = JsonParser.parseString("""{"uid": 1}""").asJsonObject

        try {
            EntityCodec.requireNested(root, "baseUserInfo", BaseUserInfoEntity::class.java, endpoint)
            fail("expected ApiException")
        } catch (error: ApiException) {
            assertTrue(error.message!!.contains("baseUserInfo"))
        }
    }

    @Test
    fun arrayDecodingDoesNotShareStateAcrossTypes() {
        val users = EntityCodec.decodeArray(
            JsonParser.parseString("""[{"uid": 1}, {"uid": 2}]"""),
            UserInfo::class.java,
            endpoint,
        )
        val bases = EntityCodec.decodeArray(
            JsonParser.parseString("""[{"uid": 9, "name": "九"}]"""),
            BaseUserInfoEntity::class.java,
            endpoint,
        )

        assertEquals(listOf("1", "2"), users.map { it.uid })
        assertEquals(listOf("9"), bases.map { it.uid })
        assertEquals("九", bases.single().name)
    }

    @Test
    fun envelopeKeepsDataRawSoTheCodecDecides() {
        // A successful envelope with a string payload must reach the codec unchanged.
        val envelope = ApiEnvelope(code = 10000, message = "ok", data = JsonParser.parseString("[]"))
        assertEquals(0, EntityCodec.decodeArray(envelope.data, UserInfo::class.java, endpoint).size)
    }
}
