package com.iptvapp.data.api

import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Query
import retrofit2.http.Url

interface XtreamApiService {
    // Roost only, and only when its login answer offers them (RoostReports.library; Roost's docs/PLAYER-API.md, section 8).
    @GET
    suspend fun roostMovies(
        @Url url: String, @Query("username") username: String, @Query("password") password: String,
        @Query("text") text: String?, @Query("category_id") categoryId: String?, @Query("limit") limit: Int, @Query("offset") offset: Int,
        @Query("kind") kind: String = "movie", @Query("action") action: String = "roost_search"
    ): Response<RoostMovies>

    @GET
    suspend fun roostSeries(
        @Url url: String, @Query("username") username: String, @Query("password") password: String,
        @Query("text") text: String?, @Query("category_id") categoryId: String?, @Query("limit") limit: Int, @Query("offset") offset: Int,
        @Query("kind") kind: String = "series", @Query("action") action: String = "roost_search"
    ): Response<RoostSeries>

    /** The groups with how many titles each has; [kind] is "movie" or "series". */
    @GET
    suspend fun roostGroups(
        @Url url: String, @Query("username") username: String, @Query("password") password: String,
        @Query("kind") kind: String, @Query("action") action: String = "roost_groups"
    ): Response<List<RoostGroup>>


    @GET
    suspend fun authenticate(
        @Url url: String,
        @Query("username") username: String,
        @Query("password") password: String
    ): Response<XtreamAuthResponse>

    @GET
    suspend fun getLiveCategories(
        @Url url: String,
        @Query("username") username: String,
        @Query("password") password: String,
        @Query("action") action: String = "get_live_categories"
    ): Response<List<Category>>

    @GET
    suspend fun getLiveStreams(
        @Url url: String,
        @Query("username") username: String,
        @Query("password") password: String,
        @Query("action") action: String = "get_live_streams",
        @retrofit2.http.Tag count: ChannelCount? = null
    ): Response<List<LiveStream>>

    @GET
    suspend fun getVodCategories(
        @Url url: String,
        @Query("username") username: String,
        @Query("password") password: String,
        @Query("action") action: String = "get_vod_categories"
    ): Response<List<Category>>

    @GET
    suspend fun getVodStreams(
        @Url url: String,
        @Query("username") username: String,
        @Query("password") password: String,
        @Query("action") action: String = "get_vod_streams",
        /** One group's movies only; null for all of them. */
        @Query("category_id") categoryId: String? = null
    ): Response<List<VodStream>>

    @GET
    suspend fun getVodInfo(
        @Url url: String,
        @Query("username") username: String,
        @Query("password") password: String,
        @Query("action") action: String = "get_vod_info",
        @Query("vod_id") vodId: Int
    ): Response<VodInfo>

    @GET
    suspend fun getSeriesCategories(
        @Url url: String,
        @Query("username") username: String,
        @Query("password") password: String,
        @Query("action") action: String = "get_series_categories"
    ): Response<List<Category>>

    @GET
    suspend fun getSeries(
        @Url url: String,
        @Query("username") username: String,
        @Query("password") password: String,
        @Query("action") action: String = "get_series",
        @Query("category_id") categoryId: String? = null
    ): Response<List<Series>>

    @GET
    suspend fun getSeriesInfo(
        @Url url: String,
        @Query("username") username: String,
        @Query("password") password: String,
        @Query("action") action: String = "get_series_info",
        @Query("series_id") seriesId: Int
    ): Response<SeriesInfo>

    @GET
    suspend fun getShortEpg(
        @Url url: String,
        @Query("username") username: String,
        @Query("password") password: String,
        @Query("action") action: String = "get_short_epg",
        @Query("stream_id") streamId: Int,
        @Query("limit") limit: Int = 4
    ): Response<EpgResponse>
}
