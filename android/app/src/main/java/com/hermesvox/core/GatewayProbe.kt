package com.hermesvox.core

import android.content.SharedPreferences
import com.hermesvox.ConnectionPhase
import java.net.HttpURLConnection
import java.net.URL
import javax.net.ssl.HttpsURLConnection

/**
 * The network half of the gateway connection probe ([com.hermesvox.VoiceController.probeConnection]).
 *
 * Both legs are bound to the profile and connection generation captured when the probe began:
 * a stale generation is fenced BEFORE a socket is opened or a header is set, so the old URL/key
 * can never meet the newly active profile's certificate (or leak a bearer key over a connection
 * the owner no longer owns). [Leg.fenced] tells the caller the leg was aborted for that reason
 * and no request reached the gateway.
 */
object GatewayProbe {
    data class Leg(
        val code: Int,
        val error: String = "",
        val body: String = "",
        val fenced: Boolean = false,
    )

    private class ProfileFencedException(message: String) : Exception(message)

    private const val TIMEOUT_MS = 8000

    /** `GET <url>` with the probe's bearer key, TLS choices and `Connection: close`. */
    fun ping(
        url: String,
        key: String,
        prefs: SharedPreferences?,
        profileId: String,
        generation: Long,
    ): Leg {
        var code = ConnectionPhase.NO_RESPONSE
        var error = ""
        var body = ""
        var fenced = false
        var c: HttpURLConnection? = null
        try {
            c = openFenced(url, prefs, profileId, generation)
            c.requestMethod = "GET"
            c.connectTimeout = TIMEOUT_MS
            c.readTimeout = TIMEOUT_MS
            c.useCaches = false
            c.setRequestProperty("Authorization", "Bearer " + key)
            code = c.responseCode
            body = try {
                Entity.body(c)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            } catch (_: Throwable) { "" }
        } catch (e: ProfileFencedException) {
            fenced = true
            error = e.message.orEmpty()
        } catch (e: Throwable) {
            // A refused server certificate names why; otherwise the CLASS NAME is the
            // diagnosis when there is no message. Never "unknown".
            error = ServerTrust.explain(e)
                ?: ConnectionPhase.reason(e.javaClass.simpleName, e.message)
        } finally {
            c?.disconnect()
        }
        return Leg(code, error, body, fenced)
    }

    /** `POST <url>` with the probe's stream-off, no-input body (M2: no model turn). */
    fun stream(
        url: String,
        key: String,
        prefs: SharedPreferences?,
        profileId: String,
        generation: Long,
    ): Leg {
        var code = ConnectionPhase.NOT_RUN
        var error = ""
        var body = ""
        var fenced = false
        var c: HttpURLConnection? = null
        try {
            c = openFenced(url, prefs, profileId, generation)
            c.requestMethod = "POST"
            c.connectTimeout = TIMEOUT_MS
            c.readTimeout = TIMEOUT_MS
            c.doOutput = true
            c.setRequestProperty("Authorization", "Bearer " + key)
            c.setRequestProperty("Content-Type", "application/json")
            // M2: the probe must NOT make the entity think. The old payload
            // {"model":"","input":"hello","stream":true} POSTed a REAL generation
            // (empty-model route -> the default entity answers "hello") and then
            // abandoned it. Now: stream OFF and no input — reachability + auth
            // only, nothing for the model to respond to.
            val payload = "{\"model\":\"\",\"stream\":false}"
            c.outputStream.use { it.write(payload.toByteArray()) }
            code = c.responseCode
            // Read the body so a missing-profile 404 is recognised here too, then
            // close it so no server-side run is left streaming for nobody.
            body = try {
                Entity.body(c)?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            } catch (_: Throwable) { "" }
        } catch (e: ProfileFencedException) {
            fenced = true
            error = e.message.orEmpty()
        } catch (e: Throwable) {
            error = ServerTrust.explain(e)
                ?: ConnectionPhase.reason(e.javaClass.simpleName, e.message)
        } finally {
            c?.disconnect()
        }
        return Leg(code, error, body, fenced)
    }

    /**
     * Opens a connection for [profileId] under [generation], or throws
     * [ProfileFencedException] after recording `profile-switched` and opening no socket when a
     * profile switch has superseded it. The TLS choices are applied only to this profile.
     */
    private fun openFenced(
        url: String,
        prefs: SharedPreferences?,
        profileId: String,
        generation: Long,
    ): HttpURLConnection {
        if (generation != MtlsConfig.generation()) {
            val reason = MtlsConfig.Reason.PROFILE_SWITCHED
            MtlsConfig.unavailable(reason, MtlsConfig.originOf(url)?.key)
            throw ProfileFencedException(reason.token)
        }
        val c = URL(url).openConnection() as HttpURLConnection
        if (c is HttpsURLConnection) {
            val reason = MtlsConfig.applyIfConfigured(c, url, prefs, profileId, generation)
            if (reason == MtlsConfig.Reason.PROFILE_SWITCHED) {
                c.disconnect()
                throw ProfileFencedException(reason.token)
            }
        }
        // 0.11 connection policy: no keep-alive reuse across requests/profile switches.
        c.setRequestProperty("Connection", "close")
        return c
    }
}
