package app.darkslide.film

/** What a film on a medium is developed from: names in [SpectralPack]. */
internal data class ProfilePair(
    val film: String,
    /** Null for a slide, which is seen directly. */
    val paper: String?,
    /** Its class in [SpectralLook.halation], where that is not the class of the profile. */
    val antihalation: String?,
)

/**
 * Which films and papers of the catalogue have a measured profile: assets/film/profiles.json, generated from
 * prototype/js/profiles.js. What is not in it, black-and-white film and paper among them, is drawn from the curves of the
 * catalogue.
 */
internal class Profiles private constructor(private val films: Map<String, Pair<String, String?>>, private val papers: Map<String, String>) {
    /** Null when the film has no profile, or its paper has none: then the curves of the catalogue develop both. */
    fun of(film: Film, paper: Paper?): ProfilePair? {
        val (profile, antihalation) = films[film.id] ?: return null
        if (film.type == FilmType.SLIDE) return ProfilePair(profile, null, antihalation)
        return ProfilePair(profile, papers[paper?.id] ?: return null, antihalation)
    }

    companion object {
        const val ASSET = "film/profiles.json"

        fun parse(json: String): Profiles {
            val root = Json.obj(Json.parse(json))
            return Profiles(
                Json.obj(root["films"]).mapValues { (_, v) -> Json.obj(v).let { it["profile"] as String to it["antihalation"] as String? } },
                Json.obj(root["papers"]).mapValues { it.value as String },
            )
        }
    }
}
