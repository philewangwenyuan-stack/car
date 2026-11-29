package com.sinelynx.bricktransporter.core.network.datasource.auth

import com.sinelynx.bricktransporter.core.model.request.auth.ChangePasswordRequest
import com.sinelynx.bricktransporter.core.model.request.auth.GetAppUserInfoRequest
import com.sinelynx.bricktransporter.core.model.request.auth.LoginRequest
import com.sinelynx.bricktransporter.core.model.request.auth.RegisterRequest
import com.sinelynx.bricktransporter.core.model.request.auth.ResetPasswordRequest
import com.sinelynx.bricktransporter.core.model.request.auth.SendCodeRequest
import com.sinelynx.bricktransporter.core.model.request.auth.VerifyCodeCheckRequest
import com.sinelynx.bricktransporter.core.model.request.auth.VerifyLoginRequest
import com.sinelynx.bricktransporter.core.network.datasource.base.NetworkDataSource
import com.sinelynx.bricktransporter.core.model.response.UserApiResponse
import com.sinelynx.bricktransporter.core.model.response.auth.AppLoginResponse
import com.sinelynx.bricktransporter.core.model.response.auth.AppUserInfoResponse
import com.sinelynx.bricktransporter.core.model.response.auth.AuthSessionResponse
import com.sinelynx.bricktransporter.core.model.response.auth.LogoutResponse
import com.sinelynx.bricktransporter.core.model.response.auth.TokenAuthorizeResponse

interface AuthNetworkDataSource : NetworkDataSource {
    suspend fun sendVerifyCode(request: SendCodeRequest): UserApiResponse<Unit>
    suspend fun register(request: RegisterRequest): UserApiResponse<AuthSessionResponse>
    suspend fun login(request: LoginRequest): AppLoginResponse
    suspend fun getAppUserInfo(token: String, request: GetAppUserInfoRequest): AppUserInfoResponse
    suspend fun authorizeToken(token: String): TokenAuthorizeResponse
    suspend fun logout(token: String): LogoutResponse
    suspend fun resetPassword(request: ResetPasswordRequest): UserApiResponse<Unit>
    suspend fun changePassword(request: ChangePasswordRequest): UserApiResponse<Unit>
    suspend fun verifyCodeCheck(request: VerifyCodeCheckRequest): UserApiResponse<Unit>
    suspend fun verifyCodeLogin(request: VerifyLoginRequest): UserApiResponse<AuthSessionResponse>
}
