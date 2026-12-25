package app.darkslide.film

import android.content.Context

internal object CatalogueParser {
    @Volatile private var cached: Catalogue? = null

    fun load(context: Context): Catalogue {
        cached?.let { return it }
        val text = context.applicationContext.assets.open(Catalogue.ASSET).use { it.readBytes().toString(Charsets.UTF_8) }
        return parse(text).also { cached = it }
    }

    fun parse(json: String): Catalogue {
        val root = Json.obj(Json.parse(json))
        val films = Json.arr(root["films"]).map { film(Json.obj(it)) }
        val papers = Json.arr(root["papers"]).map { paper(Json.obj(it)) }
        require(films.isNotEmpty()) { "catalogue: no films" }
        return Catalogue(films, papers)
    }

    private fun num(v: Any?, fallback: Double): Double = (v as? Double)?.takeIf { it.isFinite() } ?: fallback

    private fun str(v: Any?, fallback: String = ""): String = v as? String ?: fallback

    // The web engine's vec3(): an array of three, or one number for all channels.
    private fun vec3(v: Any?, fallback: DoubleArray): DoubleArray {
        if (v is Double && v.isFinite()) return doubleArrayOf(v, v, v)
        if (v is List<*> && v.size >= 3) return DoubleArray(3) { num(v[it], fallback[it]) }
        return fallback.copyOf()
    }

    private val IDENTITY = arrayOf(doubleArrayOf(1.0, 0.0, 0.0), doubleArrayOf(0.0, 1.0, 0.0), doubleArrayOf(0.0, 0.0, 1.0))

    private fun mat3(v: Any?): DoubleArray? {
        if (v !is List<*> || v.size < 3) return null
        val out = DoubleArray(9)
        for (r in 0 until 3) vec3(v[r], IDENTITY[r]).copyInto(out, r * 3)
        return out
    }

    private fun film(o: Map<String, Any?>): Film {
        val id = str(o["id"])
        require(id.isNotEmpty()) { "catalogue: a film without an id" }
        val c = o["curve"] as? Map<*, *> ?: emptyMap<String, Any?>()
        val couple = o["couple"] as? Map<*, *> ?: emptyMap<String, Any?>()
        val grain = o["grain"] as? Map<*, *> ?: emptyMap<String, Any?>()
        val hal = o["halation"] as? Map<*, *> ?: emptyMap<String, Any?>()
        val d = o["defaults"] as? Map<*, *> ?: emptyMap<String, Any?>()
        val dp = Params()
        val type = when (str(o["type"])) {
            "slide" -> FilmType.SLIDE
            "bw" -> FilmType.BW
            else -> FilmType.NEGATIVE
        }
        return Film(
            id = id,
            name = str(o["name"], id),
            short = str(o["short"], id),
            code = str(o["code"], id.uppercase()),
            group = str(o["group"]),
            type = type,
            iso = num(o["iso"], 0.0).toInt(),
            paper = o["paper"] as? String,
            papers = (o["papers"] as? List<*>)?.filterIsInstance<String>() ?: emptyList(),
            defaults = FilmDefaults(
                grain = num(d["grain"], dp.grain.toDouble()).toFloat(),
                grainSize = num(d["grainSize"], dp.grainSize.toDouble()).toFloat(),
                halation = num(d["halation"], dp.halation.toDouble()).toFloat(),
                halationRadius = num(d["halationRadius"], dp.halationRadius.toDouble()).toFloat(),
                bloom = num(d["bloom"], dp.bloom.toDouble()).toFloat(),
            ),
            // the fallbacks are the web engine's own (deriveLook and the grain and halation uniforms)
            look = FilmLook(
                gamma = vec3(c["gamma"], doubleArrayOf(0.62, 0.62, 0.62)),
                toe = vec3(c["toe"], doubleArrayOf(-1.3, -1.3, -1.3)),
                range = vec3(c["range"], doubleArrayOf(2.4, 2.4, 2.4)),
                speed = vec3(c["speed"], doubleArrayOf(0.0, 0.0, 0.0)),
                toeK = num(c["toeK"], 4.0),
                shoulderK = num(c["shoulderK"], 3.0),
                sens = mat3(o["sens"]) ?: doubleArrayOf(1.0, 0.0, 0.0, 0.0, 1.0, 0.0, 0.0, 0.0, 1.0),
                coupleSat = num(couple["sat"], 1.0),
                coupleMatrix = mat3(couple["matrix"]),
                cast = vec3(o["cast"], doubleArrayOf(0.0, 0.0, 0.0)),
                grainSize = num(grain["size"], 1.0),
                grainChroma = num(grain["chroma"], 0.5),
                halationTint = vec3(hal["tint"], doubleArrayOf(1.0, 0.32, 0.08)),
            ),
        )
    }

    private fun paper(o: Map<String, Any?>): Paper {
        val id = str(o["id"])
        require(id.isNotEmpty()) { "catalogue: a print medium without an id" }
        return Paper(
            id = id,
            name = str(o["name"], id),
            short = str(o["short"], id),
            code = str(o["code"], id.uppercase()),
            note = str(o["note"]),
            hardness = num(o["hardness"], 0.0),
            bw = o["bw"] == true,
            gamma = num(o["gamma"], 2.4),
            range = num(o["range"], 2.15),
            toeK = num(o["toeK"], 3.5),
            shoulderK = num(o["shoulderK"], 4.0),
            blackComp = num(o["blackComp"], 0.0),
            tone = vec3(o["tone"], doubleArrayOf(1.0, 1.0, 1.0)),
            base = vec3(o["base"], doubleArrayOf(1.0, 1.0, 1.0)),
        )
    }
}

internal object ParamsCodec {
    fun get(p: Params, name: String): Float? = when (name) {
        "exposure" -> p.exposure
        "temp" -> p.temp
        "tint" -> p.tint
        "push" -> p.push
        "print" -> p.print
        "grade" -> p.grade
        "chroma" -> p.chroma
        "grain" -> p.grain
        "grainSize" -> p.grainSize
        "halation" -> p.halation
        "halationRadius" -> p.halationRadius
        "bloom" -> p.bloom
        "vignette" -> p.vignette
        else -> null
    }

    fun with(p: Params, name: String, value: Float): Params {
        if (!value.isFinite()) return p
        return when (name) {
            "exposure" -> p.copy(exposure = value)
            "temp" -> p.copy(temp = value)
            "tint" -> p.copy(tint = value)
            "push" -> p.copy(push = value)
            "print" -> p.copy(print = value)
            "grade" -> p.copy(grade = value)
            "chroma" -> p.copy(chroma = value)
            "grain" -> p.copy(grain = value)
            "grainSize" -> p.copy(grainSize = value)
            "halation" -> p.copy(halation = value)
            "halationRadius" -> p.copy(halationRadius = value)
            "bloom" -> p.copy(bloom = value)
            "vignette" -> p.copy(vignette = value)
            else -> p
        }
    }

    fun merged(p: Params, json: String): Params {
        var out = p
        for ((k, v) in Json.obj(Json.parse(json))) if (v is Double) out = with(out, k, v.toFloat())
        return out
    }

    fun toJson(p: Params): String =
        Params.NAMES.joinToString(",", "{", "}") { "\"$it\":${get(p, it)}" }

    /** The web engine's defaults with a film's own values («как у плёнки»). */
    fun defaultsFor(film: Film?): Params {
        val p = Params()
        val d = film?.defaults ?: return p
        return p.copy(
            grain = d.grain, grainSize = d.grainSize, halation = d.halation,
            halationRadius = d.halationRadius, bloom = d.bloom,
        )
    }
}
