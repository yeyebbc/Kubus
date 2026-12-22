package io.github.slopcommunistcooperative.meowmos.data.model

import io.github.slopcommunistcooperative.meowmos.data.constant.KubusException
import io.github.slopcommunistcooperative.meowmos.data.platform.AppStrings
import io.github.slopcommunistcooperative.meowmos.data.platform.DefaultAppStrings

sealed interface ApiResult<out T> {
    data class Success<out T>(val data: T) : ApiResult<T>

    sealed interface Failure : ApiResult<Nothing> {
        data class Error(
            val statusCode: Int,
            val message: String,
            val rawBody: String? = null,
        ) : Failure

        data class Exception(val throwable: Throwable) : Failure
    }

    companion object {
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
        const val HTTP_NOT_FOUND = 404

        fun <T> success(data: T): ApiResult<T> = Success(data)
        fun exception(throwable: Throwable): Failure.Exception = Failure.Exception(throwable)
    }
}

fun <T> ApiResult<T>.getOrNull(): T? = (this as? ApiResult.Success)?.data

fun <T> ApiResult<T>.getOrThrow(): T = when (this) {
    is ApiResult.Success -> data
    is ApiResult.Failure.Exception -> throw throwable
    is ApiResult.Failure.Error -> throw RuntimeException(message)
}

inline fun <T, R> ApiResult<T>.mapSuccess(transform: T.() -> R): ApiResult<R> = when (this) {
    is ApiResult.Success -> ApiResult.Success(data.transform())
    is ApiResult.Failure -> this
}

inline fun <T> ApiResult<T>.onSuccess(block: ApiResult.Success<T>.() -> Unit): ApiResult<T> {
    if (this is ApiResult.Success) {
        block(this)
    }
    return this
}

suspend inline fun <T> ApiResult<T>.suspendOnSuccess(
    crossinline block: suspend ApiResult.Success<T>.() -> Unit,
): ApiResult<T> {
    if (this is ApiResult.Success) {
        block(this)
    }
    return this
}

fun <T> ApiResult<T>.getErrorMessage(strings: AppStrings = DefaultAppStrings): String = when (this) {
    is ApiResult.Success -> ""
    is ApiResult.Failure.Error -> message
    is ApiResult.Failure.Exception -> {
        val throwable = this.throwable
        if (throwable is KubusException) {
            when (throwable.code) {
                KubusException.Code.INVALID_ACCESS_TOKEN -> strings.invalidAccessToken
                KubusException.Code.ACCESS_TOKEN_INVALID -> strings.accessTokenInvalidRelogin
                KubusException.Code.INVALID_SERVER -> strings.invalidServer
                KubusException.Code.INVALID_PARAMETER -> strings.invalidParameter
                else -> throwable.message ?: throwable.toString()
            }
        } else {
            throwable.message ?: throwable.toString()
        }
    }
}

suspend inline fun <T> ApiResult<T>.suspendOnErrorMessage(
    strings: AppStrings = DefaultAppStrings,
    crossinline block: suspend (message: String) -> Unit,
): ApiResult<T> {
    if (this is ApiResult.Failure) {
        block(getErrorMessage(strings))
    }
    return this
}

suspend inline fun <T> ApiResult<T>.suspendOnNotLogin(
    crossinline block: suspend ApiResult.Failure.() -> Unit,
): ApiResult<T> {
    if (this is ApiResult.Failure.Exception && this.throwable == KubusException.notLogin) {
        block(this)
    } else if (this is ApiResult.Failure.Error && this.statusCode == ApiResult.HTTP_UNAUTHORIZED) {
        block(this)
    }
    return this
}
