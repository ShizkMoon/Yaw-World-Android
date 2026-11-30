package gh.shizkmoon.yawworld.data.api

import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * The mapper exists because every failure path used to say "登录失败" and nothing else, so 10121
 * (logged in elsewhere) and 10603 (rate limited) looked like the same bug to the person holding
 * the phone. These pin the sentences the pages now show, including the unknown-code format, which
 * is the case that keeps a new server code from degrading back to a bare operation name.
 */
class ErrorMessagesTest {
    @Test
    fun theKnownCodesReadAsInstructions() {
        assertEquals("需要完成滑块验证", ErrorMessages.forCode(10003, "登录失败"))
        assertEquals("此账号已在其他设备登录，约1小时后可重试", ErrorMessages.forCode(10121, "登录失败"))
        assertEquals("请求过于频繁，5分钟后再试", ErrorMessages.forCode(10603, "登录失败"))
        assertEquals("当前不在跑步有效时段", ErrorMessages.forCode(11016, "开始跑步失败"))
        assertEquals("跑步区域不匹配", ErrorMessages.forCode(10137, "开始跑步失败"))
        assertEquals("登录已过期，请重新登录", ErrorMessages.forCode(401, "登录失败"))
    }

    @Test
    fun theSuccessCodeIsMappedTooSoTheTableIsTheWholeVocabulary() {
        assertEquals("成功", ErrorMessages.known(10000))
    }

    @Test
    fun anUnknownCodeKeepsTheNumberAndTheOperation() {
        assertEquals("登录失败（错误码 10400）", ErrorMessages.forCode(10400, "登录失败"))
        assertEquals(
            "上传失败（错误码 10999）",
            ErrorMessages.forDisplay(ApiException("服务器繁忙", code = 10999), "上传失败"),
        )
    }

    @Test
    fun anUnknownCodeIsNotReportedAsKnown() {
        assertNull(ErrorMessages.known(10400))
    }

    @Test
    fun aCodedFailurePrefersTheCodeOverTheServersOwnSentence() {
        // The server's `message` for 10121 is machine prose; the mapped line is the actionable one.
        assertEquals(
            "此账号已在其他设备登录，约1小时后可重试",
            ErrorMessages.forDisplay(ApiException("token conflict", code = 10121), "登录失败"),
        )
    }

    @Test
    fun aNetworkFailureSaysSoInsteadOfNamingTheOperation() {
        assertEquals(ErrorMessages.NETWORK, ErrorMessages.forDisplay(IOException("failed to connect"), "登录失败"))
        assertEquals(ErrorMessages.NETWORK, ErrorMessages.forDisplay(SocketTimeoutException("timeout"), "上传失败"))
    }

    /**
     * The emulator screenshot that started this: a login with the radio off showed
     * `网络请求失败：Unable to resolve host "run.gxapp.iydsj.com": No address associated with
     * hostname`. The resolver's prose reached the page because the wrapper is an `ApiException`
     * with no code; the `UnknownHostException` underneath is the fact that matters.
     */
    @Test
    fun aTransportFailureWrappedInAnApiExceptionStillReadsAsANetworkFailure() {
        val wrapped = ApiException(
            "网络请求失败：Unable to resolve host \"run.gxapp.iydsj.com\"",
            cause = UnknownHostException("run.gxapp.iydsj.com"),
        )
        assertEquals(ErrorMessages.NETWORK, ErrorMessages.forDisplay(wrapped, "登录失败"))
    }

    @Test
    fun aTransportFailureTwoWrappersDeepIsStillRecognised() {
        val inner = IOException("ssl handshake aborted")
        val middle = ApiException("网络请求失败：${inner.message}", cause = inner)
        val outer = ApiException("登录失败：${middle.message}", cause = middle)
        assertEquals(ErrorMessages.NETWORK, ErrorMessages.forDisplay(outer, "登录失败"))
    }

    @Test
    fun anEmptyResponseSaysTheServerReturnedNothing() {
        assertEquals(
            ErrorMessages.EMPTY,
            ErrorMessages.forDisplay(ApiException(ErrorMessages.EMPTY), "登录失败"),
        )
    }

    @Test
    fun anUnreadableBodySaysSoRatherThanLeakingTheDecoderError() {
        assertEquals(
            ErrorMessages.UNREADABLE,
            ErrorMessages.forDisplay(
                ApiException("expected a JSON object", needsDecryption = true),
                "登录失败",
            ),
        )
    }

    @Test
    fun aPlainFailureKeepsItsOwnSentence() {
        assertEquals(
            "验证码未通过",
            ErrorMessages.forDisplay(ApiException("验证码未通过"), "登录失败"),
        )
    }

    @Test
    fun aFailureWithNoMessageFallsBackToTheOperationsName() {
        assertEquals("登录失败", ErrorMessages.forDisplay(ApiException(""), "登录失败"))
        assertEquals("登录失败", ErrorMessages.forDisplay(ApiException("   "), "登录失败"))
        assertEquals("绑定失败", ErrorMessages.forDisplay(RuntimeException(), "绑定失败"))
    }
}
