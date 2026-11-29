package com.sinelynx.bricktransporter.core.network.service

import com.sinelynx.bricktransporter.core.model.request.auth.ChangePasswordRequest
import com.sinelynx.bricktransporter.core.model.request.auth.GetAppUserInfoRequest
import com.sinelynx.bricktransporter.core.model.request.auth.LoginRequest
import com.sinelynx.bricktransporter.core.model.request.auth.RegisterRequest
import com.sinelynx.bricktransporter.core.model.request.auth.ResetPasswordRequest
import com.sinelynx.bricktransporter.core.model.request.auth.SendCodeRequest
import com.sinelynx.bricktransporter.core.model.request.auth.VerifyCodeCheckRequest
import com.sinelynx.bricktransporter.core.model.request.auth.VerifyLoginRequest
import com.sinelynx.bricktransporter.core.model.response.UserApiResponse
import com.sinelynx.bricktransporter.core.model.response.auth.AppLoginResponse
import com.sinelynx.bricktransporter.core.model.response.auth.AppUserInfoResponse
import com.sinelynx.bricktransporter.core.model.response.auth.AuthSessionResponse
import com.sinelynx.bricktransporter.core.model.response.auth.LogoutResponse
import com.sinelynx.bricktransporter.core.model.response.auth.TokenAuthorizeResponse
import retrofit2.http.Body
import retrofit2.http.Header
import retrofit2.http.Headers
import retrofit2.http.POST

interface AuthService {

    @POST("api/0.4/user/verify/send")
    suspend fun sendVerifyCode(@Body request: SendCodeRequest): UserApiResponse<Unit>

    @POST("api/0.4/user/register")
    suspend fun register(@Body request: RegisterRequest): UserApiResponse<AuthSessionResponse>

    @POST("/api/app/LoginNew")
    suspend fun login(@Body request: LoginRequest): AppLoginResponse

    @POST("api/app/GetAppUserInfo")
    suspend fun getAppUserInfo(
        @Header("token") token: String,
        @Body request: GetAppUserInfoRequest,
    ): AppUserInfoResponse

    @Headers("Content-Type: application/x-www-form-urlencoded")
    @POST("api/app/TokenAuthorize")
    suspend fun authorizeToken(@Header("token") token: String): TokenAuthorizeResponse

    @Headers("Content-Type: application/x-www-form-urlencoded")
    @POST("api/app/Logout")
    suspend fun logout(@Header("token") token: String): LogoutResponse

    @POST("api/0.4/user/password/reset")
    suspend fun resetPassword(@Body request: ResetPasswordRequest): UserApiResponse<Unit>

    @POST("api/0.4/user/password/change")
    suspend fun changePassword(@Body request: ChangePasswordRequest): UserApiResponse<Unit>

    @POST("api/0.4/user/verify/check")
    suspend fun verifyCodeCheck(@Body request: VerifyCodeCheckRequest): UserApiResponse<Unit>

    @POST("api/0.4/user/login/verify")
    suspend fun verifyCodeLogin(@Body request: VerifyLoginRequest): UserApiResponse<AuthSessionResponse>
}
