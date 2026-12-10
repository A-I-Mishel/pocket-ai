package com.pocketai.pocket.auth

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import com.google.firebase.auth.EmailAuthProvider
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.auth.FirebaseAuthException
import com.google.firebase.auth.ktx.auth
import com.google.firebase.ktx.Firebase

class AuthViewModel : ViewModel() {
    private val auth: FirebaseAuth = Firebase.auth

    var currentUser by mutableStateOf(auth.currentUser)
        private set

    var isLoading by mutableStateOf(false)
        private set

    var isDeletingAccount by mutableStateOf(false)
        private set

    /** Set after a successful account deletion so local data can be wiped. */
    var accountDeleted by mutableStateOf(false)
        private set

    var errorMessage by mutableStateOf<String?>(null)
        private set

    var infoMessage by mutableStateOf<String?>(null)
        private set

    fun signIn(email: String, pass: String) {
        if (email.isBlank() || pass.isBlank()) {
            errorMessage = "Please fill all fields"
            return
        }
        isLoading = true
        errorMessage = null
        infoMessage = null
        accountDeleted = false
        auth.signInWithEmailAndPassword(email.trim(), pass)
            .addOnCompleteListener { task ->
                isLoading = false
                if (task.isSuccessful) {
                    currentUser = auth.currentUser
                    if (auth.currentUser?.isEmailVerified == false) {
                        infoMessage = "Signed in. Your email is not verified yet."
                    }
                } else {
                    errorMessage = friendlyError(task.exception)
                }
            }
    }

    fun signUp(email: String, pass: String) {
        if (email.isBlank() || pass.isBlank()) {
            errorMessage = "Please fill all fields"
            return
        }
        isLoading = true
        errorMessage = null
        infoMessage = null
        accountDeleted = false
        auth.createUserWithEmailAndPassword(email.trim(), pass)
            .addOnCompleteListener { task ->
                isLoading = false
                if (task.isSuccessful) {
                    currentUser = auth.currentUser
                    auth.currentUser?.sendEmailVerification()
                    infoMessage = "Account created. Check your email to verify it."
                } else {
                    errorMessage = friendlyError(task.exception)
                }
            }
    }

    fun resetPassword(email: String) {
        if (email.isBlank()) {
            errorMessage = "Enter your email address first."
            return
        }
        isLoading = true
        errorMessage = null
        infoMessage = null
        auth.sendPasswordResetEmail(email.trim())
            .addOnCompleteListener { task ->
                isLoading = false
                if (task.isSuccessful) {
                    infoMessage = "Password reset email sent to ${email.trim()}."
                } else {
                    errorMessage = friendlyError(task.exception)
                }
            }
    }

    /**
     * Deletes the Firebase account and asks MainActivity to erase the local
     * Pocket data. Firebase requires a recent sign-in, so the password is used
     * to reauthenticate first.
     */
    fun deleteAccount(password: String) {
        val user = auth.currentUser
        val email = user?.email
        if (user == null || email == null) {
            errorMessage = "Please sign in again before deleting your account."
            return
        }
        if (password.isBlank()) {
            errorMessage = "Enter your password to confirm."
            return
        }

        isDeletingAccount = true
        errorMessage = null
        infoMessage = null

        val credential = EmailAuthProvider.getCredential(email, password)
        user.reauthenticate(credential).addOnCompleteListener { reauth ->
            if (!reauth.isSuccessful) {
                isDeletingAccount = false
                errorMessage = friendlyError(reauth.exception)
                return@addOnCompleteListener
            }
            user.delete().addOnCompleteListener { deletion ->
                isDeletingAccount = false
                if (deletion.isSuccessful) {
                    accountDeleted = true
                    currentUser = null
                } else {
                    errorMessage = friendlyError(deletion.exception)
                }
            }
        }
    }

    fun signOut() {
        auth.signOut()
        currentUser = null
        accountDeleted = false
        errorMessage = null
        infoMessage = null
    }

    fun clearMessages() {
        errorMessage = null
        infoMessage = null
    }

    fun setError(message: String) {
        errorMessage = message
        infoMessage = null
    }

    private fun friendlyError(exception: Exception?): String {
        val code = (exception as? FirebaseAuthException)?.errorCode
        return when (code) {
            "ERROR_INVALID_CREDENTIAL",
            "ERROR_INVALID_LOGIN_CREDENTIALS",
            "ERROR_WRONG_PASSWORD",
            "ERROR_USER_NOT_FOUND" -> "Incorrect email or password."

            "ERROR_INVALID_EMAIL" -> "That email address is not valid."
            "ERROR_EMAIL_ALREADY_IN_USE" -> "An account already exists for this email."
            "ERROR_WEAK_PASSWORD" -> "Choose a password with at least 6 characters."
            "ERROR_TOO_MANY_REQUESTS" -> "Too many attempts. Try again later."
            "ERROR_NETWORK_REQUEST_FAILED" -> "No connection. Check your internet and try again."
            "ERROR_REQUIRES_RECENT_LOGIN" -> "Please sign in again, then delete the account."
            "ERROR_USER_DISABLED" -> "This account has been disabled."
            else -> "Something went wrong. Please try again."
        }
    }
}
