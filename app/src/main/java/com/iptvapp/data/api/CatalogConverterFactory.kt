package com.iptvapp.data.api

import com.google.gson.GsonBuilder
import com.google.gson.JsonIOException
import com.google.gson.TypeAdapter
import com.google.gson.stream.JsonReader
import com.google.gson.stream.JsonToken
import com.google.gson.stream.JsonWriter
import okhttp3.ResponseBody
import retrofit2.Converter
import retrofit2.Retrofit
import java.io.IOException
import java.lang.reflect.ParameterizedType
import java.lang.reflect.Type
import java.lang.reflect.WildcardType

/** A provider's list that is more than this device can hold. [kind] is "movies", "series" or "channels". Short: a toast shows two lines. */
class CatalogTooBig(val kind: String, val seen: Int) : IOException(
    "Too many $kind for this device (over ${"%,d".format(java.util.Locale.US, seen)}). " +
        (if (kind == "channels") "Turn on Show USA Channels Only, or pick" else "Pick") + " fewer countries or categories with your provider."
)

/** How many channels of one list have come in. Given to the request for that list, so two downloads never mix. */
class ChannelCount { val read = kotlinx.coroutines.flow.MutableStateFlow(0) }

/**
 * Reads the channel, movie and series lists one title at a time, and gives up on one this device
 * can't hold. A server that joins several providers can list over a million movies: read whole, that
 * filled the memory and closed the app at every start (v8.72). It stops at a count, or earlier when
 * memory runs low, closes the connection (nothing more is downloaded) and fails with [CatalogTooBig]
 * like any other failed refresh, so what is stored stays. Everything else is left to Gson.
 */
class CatalogConverterFactory(
    private val maxTitles: Int = MAX_TITLES,
    private val maxChannelsRead: Int = MAX_CHANNELS_READ,
    private val memoryLow: () -> Boolean = ::heapIsLow,
) : Converter.Factory() {

    override fun responseBodyConverter(type: Type, annotations: Array<out Annotation>, retrofit: Retrofit): Converter<ResponseBody, *>? {
        if (type !is ParameterizedType || type.rawType != List::class.java) return null
        return when (type.actualTypeArguments[0].let { if (it is WildcardType) it.upperBounds[0] else it }) {
            VodStream::class.java -> converter(VodStream::class.java, "movies", maxTitles)
            Series::class.java -> converter(Series::class.java, "series", maxTitles)
            LiveStream::class.java -> converter(LiveStream::class.java, "channels", maxChannelsRead)
            else -> null
        }
    }

    private fun <T : Any> converter(item: Class<T>, kind: String, max: Int) = Converter<ResponseBody, List<T>?> { body ->
        val count = intArrayOf(0)
        body.use {
            try {
                read(it, item, kind, max, count)
            } catch (_: OutOfMemoryError) {
                // Everything read so far is let go by now, so there is room again to say so.
                throw CatalogTooBig(kind, count[0])
            }
        }
    }

    private fun <T : Any> read(body: ResponseBody, item: Class<T>, kind: String, max: Int, count: IntArray): List<T>? {
        // The same category, file type and date text comes back thousands of times: kept once each.
        val gson = GsonBuilder().registerTypeAdapter(String::class.java, SharedStrings()).create()
        val adapter = gson.getAdapter(item)
        val reader = gson.newJsonReader(body.charStream())
        if (reader.peek() == JsonToken.NULL) return null
        val out = ArrayList<T>()
        val watched = if (kind == "channels") onThisThread.get() else null
        watched?.read?.value = 0
        reader.beginArray()
        while (reader.hasNext()) {
            if (out.size >= max || (out.size % CHECK_EVERY == CHECK_EVERY - 1 && memoryLow())) throw CatalogTooBig(kind, out.size)
            adapter.read(reader)?.let { out.add(it) }
            count[0] = out.size
            if (watched != null && out.size % TELL_EVERY == 0) watched.read.value = out.size
        }
        watched?.read?.value = out.size
        reader.endArray()
        if (reader.peek() != JsonToken.END_DOCUMENT) throw JsonIOException("JSON document was not fully consumed.")
        return out
    }

    /** Reads text as Gson does, keeping one copy of each short text that repeats. One list's use only. */
    private class SharedStrings : TypeAdapter<String?>() {
        private val seen = HashMap<String, String>()
        override fun read(reader: JsonReader): String? {
            val s = when (reader.peek()) {
                JsonToken.NULL -> { reader.nextNull(); return null }
                JsonToken.BOOLEAN -> reader.nextBoolean().toString()
                else -> reader.nextString()
            }
            if (s.length > SHARED_LENGTH) return s
            seen[s]?.let { return it }
            if (seen.size < SHARED_COUNT) seen[s] = s
            return s
        }
        override fun write(out: JsonWriter, value: String?) { out.value(value) }
    }

    companion object {
        private const val TELL_EVERY = 250

        /**
         * A converter isn't told which request its list belongs to. OkHttp hands over the answer on the
         * thread that sent the request, so this, on the app's client, leaves that request's count there.
         * Set for every request, so none finds the count of an earlier one.
         */
        private val onThisThread = ThreadLocal<ChannelCount?>()
        val interceptor = okhttp3.Interceptor { chain ->
            onThisThread.set(chain.request().tag(ChannelCount::class.java))
            chain.proceed(chain.request())
        }

        /** Movies, or series, from one provider. Large single providers list about 200,000 movies, which works. */
        const val MAX_TITLES = 250_000
        /** Channels read before Show USA Channels Only picks from them. */
        const val MAX_CHANNELS_READ = 500_000
        /** Channels kept from one provider. The largest single providers list about 90,000. */
        const val MAX_CHANNELS = 150_000
        private const val CHECK_EVERY = 2_000
        private const val SHARED_LENGTH = 24
        private const val SHARED_COUNT = 10_000

        /** Less than an eighth of what the app may use is free, even after tidying up. */
        private fun heapIsLow(): Boolean {
            val r = Runtime.getRuntime()
            fun low() = r.maxMemory() - (r.totalMemory() - r.freeMemory()) < r.maxMemory() / 8
            if (!low()) return false
            r.gc()
            return low()
        }
    }
}
