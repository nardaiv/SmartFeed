// "Sign in with Google" through Android Credential Manager: returns a Google ID token, which the cloud
// server verifies (CloudClient.googleLogin). Needs Google Play services and a Google account on the phone;
// email/password stays available as the fallback.
package dev.petfeeder.app.cloud

import android.content.Context
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.google.android.libraries.identity.googleid.GoogleIdTokenParsingException
import java.io.IOException

object GoogleSignIn {
    /** The user closed the Google sheet: not an error worth a message. */
    class Cancelled : Exception()

    /** [activityContext] must be an Activity (the sheet is shown over it); [webClientId] is the *Web* client ID. */
    suspend fun idToken(activityContext: Context, webClientId: String): String {
        val request = GetCredentialRequest.Builder()
            .addCredentialOption(GetSignInWithGoogleOption.Builder(webClientId).build())
            .build()
        val result = try {
            CredentialManager.create(activityContext).getCredential(activityContext, request)
        } catch (e: GetCredentialCancellationException) {
            throw Cancelled()
        } catch (e: NoCredentialException) {
            throw IOException("No Google account on this phone. Add one in Android settings, or use email and password.")
        } catch (e: GetCredentialException) {
            throw IOException("Google sign-in failed: ${e.message ?: e.type}")
        }
        val cred = result.credential
        if (cred is CustomCredential && cred.type == GoogleIdTokenCredential.TYPE_GOOGLE_ID_TOKEN_CREDENTIAL) {
            try {
                return GoogleIdTokenCredential.createFrom(cred.data).idToken
            } catch (e: GoogleIdTokenParsingException) {
                throw IOException("Google sign-in returned an unreadable token")
            }
        }
        throw IOException("Google sign-in returned an unexpected credential")
    }
}
