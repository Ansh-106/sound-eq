package com.example.model

/**
 * Comprehensive 100% Local Offline Earth Sound & Music Genre Preset Library.
 *
 * Covers every major music genre, subgenre, regional world tradition, cinema, gaming,
 * spoken-word, and acoustic scenario on Earth (200+ engineered presets across 11 global
 * categories, combining with the 25 flagship Industry/Master/1M Stereo presets for 225+ total).
 *
 * Memory Design:
 * - Passes `bands15 = null` and `peqBands = null` so 15-band and 10-band PEQ curves are
 *   derived lazily via `StudioPreset.effectiveBands15` / `effectivePeqBands` only when
 *   applied — keeping total JVM heap footprint under ~180 KB.
 * - Every curve obeys strict studio headroom (`preampDb` in `-2.0f..0.0f`) and balanced
 *   10-band frequency contours (`31, 62, 125, 250, 500, 1k, 2k, 4k, 8k, 16k Hz`).
 */
object WorldGenrePresetLibrary {

    const val CAT_INDIAN_FOLK = "Indian & Folk"
    const val CAT_POP_VOCAL = "Pop & Vocal"
    const val CAT_HIPHOP_RNB = "Hip-Hop & R&B"
    const val CAT_ELECTRONIC = "Electronic & EDM"
    const val CAT_ROCK_METAL = "Rock & Metal"
    const val CAT_JAZZ_BLUES = "Jazz & Blues"
    const val CAT_CLASSICAL = "Classical & Score"
    const val CAT_LATIN_REGGAE = "Latin & Reggae"
    const val CAT_AFRICAN_ME = "African & Middle East"
    const val CAT_WORLD_TRAD = "World & Traditional"
    const val CAT_CINEMA_UTILITY = "Cinema & Utility"

    val allCategories: List<String> = listOf(
        "All",
        "User",
        "Industry",
        "1M Stereo",
        "Master",
        CAT_INDIAN_FOLK,
        CAT_POP_VOCAL,
        CAT_HIPHOP_RNB,
        CAT_ELECTRONIC,
        CAT_ROCK_METAL,
        CAT_JAZZ_BLUES,
        CAT_CLASSICAL,
        CAT_LATIN_REGGAE,
        CAT_AFRICAN_ME,
        CAT_WORLD_TRAD,
        CAT_CINEMA_UTILITY
    )

    private fun genrePreset(
        id: String,
        title: String,
        subtitle: String,
        category: String,
        bands: List<Float>,
        preampDb: Float,
        bassBoost: Boolean = false,
        vocalClarity: Boolean = false,
        trebleAir: Boolean = false,
        masterDsp: MasterDspMode = MasterDspMode.STUDIO_GLUE,
        betaDsp: BetaDspMode = BetaDspMode.BINAURAL_HRTF_3D,
        spatialMode: SpatialRenderMode = SpatialRenderMode.BINAURAL,
        spatialWidth: Float = 1.20f,
        spatialDepth: Float = 0.44f,
        spatialRoomSize: Float = 0.22f,
        msWidth: Float = 1.16f,
        vocalFocus: Float = 0.74f,
        sepMode: SoundSeparationMode = SoundSeparationMode.AUTO_AI,
        subExciter: Float = 0.46f,
        glue: Float = 0.50f,
        punch: Float = 0.54f
    ): StudioPreset = StudioPreset(
        id = id,
        title = title,
        subtitle = subtitle,
        category = category,
        bands = bands,
        preampDb = preampDb.coerceIn(-2.0f, 0.0f),
        bassBoost = bassBoost,
        vocalClarity = vocalClarity,
        trebleAir = trebleAir,
        speakerProtection = true,
        masterDsp = masterDsp,
        betaDsp = betaDsp,
        isUserPreset = false,
        spatialMode = spatialMode,
        spatialWidth = spatialWidth,
        spatialDepth = spatialDepth,
        spatialRoomSize = spatialRoomSize,
        msImagerWidth = msWidth,
        stereoVocalCenterFocus = vocalFocus,
        stereoLayoutName = "1M Stereo: $title",
        soundSeparationMode = sepMode,
        subExciterAmount = subExciter,
        multibandGlueAmount = glue,
        transientPunchAmount = punch,
        limiterCeilingDb = -0.5f,
        bands15 = null,
        peqBands = null
    )

    /** Search keywords indexed by preset ID for instant offline search and Smart Auto matching. */
    private val searchKeywordsMap: MutableMap<String, String> = LinkedHashMap(256)

    private fun register(preset: StudioPreset, keywords: String): StudioPreset {
        searchKeywordsMap[preset.id] = keywords.lowercase()
        return preset
    }

    fun keywordsFor(presetId: String): String = searchKeywordsMap[presetId] ?: ""

    fun matchesQuery(preset: StudioPreset, normalizedQuery: String): Boolean {
        if (normalizedQuery.isBlank()) return true
        if (preset.title.lowercase().contains(normalizedQuery)) return true
        if (preset.subtitle.lowercase().contains(normalizedQuery)) return true
        if (preset.category.lowercase().contains(normalizedQuery)) return true
        val kw = searchKeywordsMap[preset.id]
        return kw != null && kw.contains(normalizedQuery)
    }

    val allWorldPresets: List<StudioPreset> by lazy {
        buildList(220) {
            // =========================================================================
            // 1. INDIAN & SOUTH ASIAN FOLK (20 Presets)
            // =========================================================================
            add(register(genrePreset(
                id = "wg_himachali_nati",
                title = "Himachali Nati & Kulluvi",
                subtitle = "Dhol-nagada punch, crisp shehnai & mountain folk air",
                category = CAT_INDIAN_FOLK,
                bands = listOf(2.6f, 3.8f, 2.2f, -1.5f, 0.4f, 1.9f, 3.0f, 2.2f, 1.8f, 2.2f),
                preampDb = -1.2f, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                spatialMode = SpatialRenderMode.HYBRID_HRTF_XTC, vocalFocus = 0.84f,
                sepMode = SoundSeparationMode.PAHARI_FOLK, punch = 0.64f
            ), "himachal kullu kangra mandi shimla sirmaur kinnaur chamba nati pahadi dhol"))

            add(register(genrePreset(
                id = "wg_garhwali_kumaoni",
                title = "Garhwali & Kumaoni Folk",
                subtitle = "Hudka percussion, warm bansuri flute & clear folk vocals",
                category = CAT_INDIAN_FOLK,
                bands = listOf(2.2f, 3.4f, 2.0f, -1.4f, 0.6f, 2.0f, 2.8f, 2.0f, 1.6f, 2.0f),
                preampDb = -1.1f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                vocalFocus = 0.85f, sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "uttarakhand garhwal kumaon pahadi hudka bansuri flute folk"))

            add(register(genrePreset(
                id = "wg_bollywood_modern",
                title = "Bollywood Modern",
                subtitle = "Lush orchestral vocals, punchy dhol-kick & wide synth sheen",
                category = CAT_INDIAN_FOLK,
                bands = listOf(3.8f, 3.6f, 1.4f, -1.6f, 0.2f, 1.8f, 2.6f, 2.0f, 1.4f, 2.0f),
                preampDb = -1.4f, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                spatialWidth = 1.26f, vocalFocus = 0.80f, sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "hindi film song bollywood romantic dance party arijit shreya rahman"))

            add(register(genrePreset(
                id = "wg_bollywood_retro",
                title = "Bollywood Classic Retro",
                subtitle = "Golden-era analog warmth, violin strings & velvet vocals",
                category = CAT_INDIAN_FOLK,
                bands = listOf(1.2f, 2.0f, 1.4f, -0.8f, 0.8f, 2.2f, 2.4f, 1.2f, 0.4f, 0.8f),
                preampDb = -0.9f, vocalClarity = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                vocalFocus = 0.86f, sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "old hindi classic 70s 80s 90s kishore lata rafi retro bollywood"))

            add(register(genrePreset(
                id = "wg_punjabi_bhangra",
                title = "Punjabi Bhangra & Dhol",
                subtitle = "Thunderous dhol thump, tumbi bite & energetic chorus",
                category = CAT_INDIAN_FOLK,
                bands = listOf(4.6f, 5.0f, 2.6f, -1.4f, 0.2f, 1.6f, 2.8f, 2.2f, 1.6f, 1.8f),
                preampDb = -1.6f, bassBoost = true, vocalClarity = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                vocalFocus = 0.76f, sepMode = SoundSeparationMode.PAHARI_FOLK, punch = 0.70f
            ), "punjabi bhangra dhol tumbi giddha wedding dance"))

            add(register(genrePreset(
                id = "wg_punjabi_pop",
                title = "Punjabi Pop & Urban",
                subtitle = "Deep 808 groove, clean swagger vocals & glossy hi-hats",
                category = CAT_INDIAN_FOLK,
                bands = listOf(5.0f, 4.4f, 1.6f, -1.8f, -0.2f, 1.5f, 2.5f, 2.0f, 1.6f, 2.0f),
                preampDb = -1.6f, bassBoost = true, vocalClarity = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                vocalFocus = 0.80f, sepMode = SoundSeparationMode.HIP_HOP_POP, subExciter = 0.62f
            ), "punjabi pop hip hop urban trap diljit ap dhillon sidhu karan"))

            add(register(genrePreset(
                id = "wg_sufi_qawwali",
                title = "Sufi & Qawwali",
                subtitle = "Resonant harmonium, crisp handclaps, tabla & soaring voice",
                category = CAT_INDIAN_FOLK,
                bands = listOf(1.8f, 2.6f, 1.4f, -1.4f, 0.8f, 2.4f, 3.0f, 2.0f, 1.4f, 2.0f),
                preampDb = -1.1f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                spatialWidth = 1.24f, spatialRoomSize = 0.30f, vocalFocus = 0.84f,
                sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "sufi qawwali nusrat harmonium tabla mystic spiritual coke studio"))

            add(register(genrePreset(
                id = "wg_ghazal_intimate",
                title = "Ghazal & Poetry",
                subtitle = "Silky intimate voice, delicate tabla bols & acoustic sitar",
                category = CAT_INDIAN_FOLK,
                bands = listOf(0.8f, 1.6f, 0.8f, -1.2f, 0.6f, 2.2f, 2.6f, 1.6f, 1.0f, 1.6f),
                preampDb = -0.8f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                vocalFocus = 0.88f, sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "ghazal jagjit mehdi hassan poetry urdu hindi acoustic vocal"))

            add(register(genrePreset(
                id = "wg_hindustani_classical",
                title = "Hindustani Classical",
                subtitle = "Tanpura drone warmth, sitar/sarod shimmer & tabla resonance",
                category = CAT_INDIAN_FOLK,
                bands = listOf(1.2f, 2.0f, 1.2f, -0.6f, 0.6f, 1.6f, 2.2f, 2.0f, 1.8f, 2.4f),
                preampDb = -0.9f, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                spatialWidth = 1.26f, spatialRoomSize = 0.28f, vocalFocus = 0.80f,
                sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "hindustani raga sitar sarod bansuri santoor tabla tanpura classical india"))

            add(register(genrePreset(
                id = "wg_carnatic_classical",
                title = "Carnatic Classical",
                subtitle = "Mridangam articulation, violin/veena harmonics & vocal gamakas",
                category = CAT_INDIAN_FOLK,
                bands = listOf(0.8f, 1.8f, 1.0f, -1.0f, 0.8f, 2.0f, 2.6f, 2.2f, 1.6f, 2.2f),
                preampDb = -0.9f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                vocalFocus = 0.82f, sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "carnatic south indian mridangam veena violin kriti raga classical"))

            add(register(genrePreset(
                id = "wg_bhajan_devotional",
                title = "Bhajan, Kirtan & Aarti",
                subtitle = "Pure devotional vocal center, manjira bell shimmer & temple depth",
                category = CAT_INDIAN_FOLK,
                bands = listOf(1.4f, 2.0f, 1.0f, -1.4f, 0.6f, 2.2f, 2.8f, 1.8f, 1.4f, 2.0f),
                preampDb = -1.0f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                spatialRoomSize = 0.30f, vocalFocus = 0.86f, sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "bhajan kirtan aarti mantra shiv krishna hanuman devotional spiritual temple"))

            add(register(genrePreset(
                id = "wg_south_mass_tollywood",
                title = "South Mass & Tollywood",
                subtitle = "Explosive kuthu percussion, cinema brass & high-impact bass",
                category = CAT_INDIAN_FOLK,
                bands = listOf(4.8f, 4.6f, 2.2f, -1.6f, 0.4f, 1.8f, 2.8f, 2.4f, 1.8f, 2.2f),
                preampDb = -1.6f, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                spatialWidth = 1.28f, sepMode = SoundSeparationMode.CINEMA_SPATIAL, punch = 0.70f
            ), "tollywood kollywood tamil telugu malayalam kannada kuthu mass bgm anirudh"))

            add(register(genrePreset(
                id = "wg_rajasthani_folk",
                title = "Rajasthani & Manganiyar",
                subtitle = "Khartal clicks, kamaicha bow strings & desert vocal resonance",
                category = CAT_INDIAN_FOLK,
                bands = listOf(2.0f, 3.0f, 1.6f, -1.2f, 0.6f, 2.0f, 2.8f, 2.4f, 1.8f, 2.0f),
                preampDb = -1.1f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "rajasthan marwari manganiyar langa khartal sarangi folk desert"))

            add(register(genrePreset(
                id = "wg_marathi_lavani",
                title = "Marathi Lavani & Dholki",
                subtitle = "Snappy dholki beats, ghungroo sparkle & expressive vocals",
                category = CAT_INDIAN_FOLK,
                bands = listOf(2.8f, 3.8f, 2.0f, -1.4f, 0.6f, 2.0f, 2.8f, 2.2f, 1.6f, 2.0f),
                preampDb = -1.2f, vocalClarity = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "marathi lavani dholki powada folk maharashtra"))

            add(register(genrePreset(
                id = "wg_bengali_rabindra",
                title = "Rabindra Sangeet & Baul",
                subtitle = "Ektara warmth, esraj strings & poetic vocal clarity",
                category = CAT_INDIAN_FOLK,
                bands = listOf(1.2f, 2.0f, 1.2f, -1.0f, 0.8f, 2.2f, 2.6f, 1.6f, 1.2f, 1.8f),
                preampDb = -0.9f, vocalClarity = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                vocalFocus = 0.86f, sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "bengali rabindra sangeet baul ektara kolkata folk tagore"))

            add(register(genrePreset(
                id = "wg_kashmiri_rouf",
                title = "Kashmiri Folk & Santoor",
                subtitle = "Crystalline santoor plucks, rabab body & tranquil valley air",
                category = CAT_INDIAN_FOLK,
                bands = listOf(1.4f, 2.2f, 1.0f, -1.2f, 0.4f, 1.8f, 2.6f, 2.4f, 2.0f, 2.6f),
                preampDb = -1.0f, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "kashmiri rouf santoor rabab sufiana folk valley"))

            add(register(genrePreset(
                id = "wg_assamese_bihu",
                title = "Assamese Bihu & Northeast",
                subtitle = "Pepa horn brilliance, dhol rhythm & lively vocal energy",
                category = CAT_INDIAN_FOLK,
                bands = listOf(2.4f, 3.4f, 1.8f, -1.4f, 0.6f, 2.0f, 2.8f, 2.2f, 1.6f, 1.8f),
                preampDb = -1.1f, vocalClarity = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "assam bihu pepa gogona northeast folk"))

            add(register(genrePreset(
                id = "wg_gujarati_garba",
                title = "Gujarati Garba & Dandiya",
                subtitle = "Festive dhol-dandiya snap, chorus punch & bright brass",
                category = CAT_INDIAN_FOLK,
                bands = listOf(3.4f, 4.2f, 2.2f, -1.4f, 0.4f, 1.8f, 2.6f, 2.2f, 1.8f, 2.0f),
                preampDb = -1.3f, bassBoost = true, vocalClarity = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "gujarati garba dandiya navratri folk festival"))

            add(register(genrePreset(
                id = "wg_haryanvi_folk",
                title = "Haryanvi & Desi Bass",
                subtitle = "Heavy kick slam, punchy bassline & clear forward vocals",
                category = CAT_INDIAN_FOLK,
                bands = listOf(4.6f, 4.4f, 2.0f, -1.6f, 0.2f, 1.6f, 2.6f, 1.8f, 1.4f, 1.6f),
                preampDb = -1.5f, bassBoost = true, vocalClarity = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "haryanvi desi ragni bass dj folk"))

            add(register(genrePreset(
                id = "wg_indian_indie_fusion",
                title = "Indian Indie & Folk Fusion",
                subtitle = "Acoustic guitars, tabla-drums groove & spacious indie vocals",
                category = CAT_INDIAN_FOLK,
                bands = listOf(2.4f, 2.8f, 1.2f, -1.4f, 0.4f, 1.8f, 2.6f, 2.0f, 1.4f, 2.0f),
                preampDb = -1.1f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                sepMode = SoundSeparationMode.ROCK_LIVE
            ), "indian indie fusion rock coke studio pratik local train"))

            // =========================================================================
            // 2. POP & VOCAL (18 Presets)
            // =========================================================================
            add(register(genrePreset(
                id = "wg_global_pop",
                title = "Global Pop",
                subtitle = "Polished radio punch, gleaming chorus vocals & wide synths",
                category = CAT_POP_VOCAL,
                bands = listOf(3.2f, 3.4f, 1.2f, -1.6f, 0.0f, 1.6f, 2.6f, 2.2f, 1.6f, 2.2f),
                preampDb = -1.3f, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                vocalFocus = 0.80f, sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "pop top 40 billboard mainstream hit radio chart"))

            add(register(genrePreset(
                id = "wg_kpop",
                title = "K-Pop",
                subtitle = "Ultra-crisp vocal layering, tight sub-drop & dazzling stereo highs",
                category = CAT_POP_VOCAL,
                bands = listOf(4.2f, 3.8f, 1.2f, -1.8f, -0.2f, 1.8f, 3.0f, 2.6f, 2.0f, 2.6f),
                preampDb = -1.5f, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                spatialWidth = 1.30f, msWidth = 1.26f, vocalFocus = 0.78f,
                sepMode = SoundSeparationMode.ELECTRONIC_EDM, punch = 0.66f
            ), "kpop k-pop korean pop bts blackpink stray kids twice newjeans idol"))

            add(register(genrePreset(
                id = "wg_jpop",
                title = "J-Pop & City Pop",
                subtitle = "Sparkling slap bass, crisp keyboards & bright anime-grade vocals",
                category = CAT_POP_VOCAL,
                bands = listOf(2.6f, 3.0f, 1.4f, -1.4f, 0.4f, 2.0f, 2.8f, 2.4f, 1.8f, 2.4f),
                preampDb = -1.2f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                spatialWidth = 1.24f, sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "jpop j-pop japanese pop city pop yoasobi anime opening"))

            add(register(genrePreset(
                id = "wg_cpop_mandopop",
                title = "C-Pop & Mandopop",
                subtitle = "Velvety ballad vocals, piano clarity & delicate strings",
                category = CAT_POP_VOCAL,
                bands = listOf(1.8f, 2.2f, 1.0f, -1.2f, 0.6f, 2.0f, 2.6f, 1.8f, 1.2f, 1.8f),
                preampDb = -1.0f, vocalClarity = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                vocalFocus = 0.84f, sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "cpop mandopop cantopop chinese pop taiwan ballad"))

            add(register(genrePreset(
                id = "wg_synth_pop",
                title = "Synth-Pop & 80s Pop",
                subtitle = "Lush analog pads, gated snare snap & neon chorus sheen",
                category = CAT_POP_VOCAL,
                bands = listOf(3.4f, 3.6f, 1.4f, -1.4f, 0.0f, 1.4f, 2.4f, 2.2f, 2.0f, 2.4f),
                preampDb = -1.3f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                spatialWidth = 1.28f, sepMode = SoundSeparationMode.ELECTRONIC_EDM
            ), "synthpop synth-pop 80s new wave electro pop neon"))

            add(register(genrePreset(
                id = "wg_indie_pop",
                title = "Indie Pop & Alt-Pop",
                subtitle = "Warm jangly guitars, airy bedroom vocals & bouncy bass",
                category = CAT_POP_VOCAL,
                bands = listOf(2.4f, 2.8f, 1.2f, -1.2f, 0.4f, 1.8f, 2.4f, 1.8f, 1.4f, 2.0f),
                preampDb = -1.0f, vocalClarity = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.ROCK_LIVE
            ), "indie pop alt-pop alternative pop bedroom pop"))

            add(register(genrePreset(
                id = "wg_dream_pop",
                title = "Dream Pop & Ethereal",
                subtitle = "Floating reverb clouds, soft bass halo & breathy vocals",
                category = CAT_POP_VOCAL,
                bands = listOf(2.6f, 2.4f, 1.0f, -1.0f, -0.2f, 1.4f, 2.2f, 2.0f, 2.0f, 2.6f),
                preampDb = -1.1f, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.MICRO_HAAS_360,
                spatialWidth = 1.34f, spatialDepth = 0.56f, spatialRoomSize = 0.34f,
                sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "dream pop ethereal shoegaze ambient pop reverb"))

            add(register(genrePreset(
                id = "wg_hyperpop",
                title = "Hyperpop & Glitch Pop",
                subtitle = "Max-impact 808s, razor synth highs & de-harshed sibilance",
                category = CAT_POP_VOCAL,
                bands = listOf(4.8f, 4.2f, 1.2f, -2.0f, -0.6f, 1.2f, 2.4f, 2.2f, 1.6f, 2.4f),
                preampDb = -1.7f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                spatialWidth = 1.32f, sepMode = SoundSeparationMode.ELECTRONIC_EDM
            ), "hyperpop glitchcore pc music digicore pop"))

            add(register(genrePreset(
                id = "wg_disco",
                title = "Disco & Nu-Disco",
                subtitle = "Four-on-the-floor kick, glossy string stabs & funky hi-hats",
                category = CAT_POP_VOCAL,
                bands = listOf(3.4f, 4.0f, 2.0f, -1.2f, 0.2f, 1.6f, 2.4f, 2.4f, 2.0f, 2.2f),
                preampDb = -1.3f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.ELECTRONIC_EDM
            ), "disco nu-disco 70s dance groove boogie funk"))

            add(register(genrePreset(
                id = "wg_funk",
                title = "Funk & P-Funk",
                subtitle = "Rubber slap bass, razor rhythm guitar & punchy horn stabs",
                category = CAT_POP_VOCAL,
                bands = listOf(3.6f, 4.4f, 2.4f, -1.4f, 0.6f, 1.8f, 2.8f, 2.2f, 1.4f, 1.6f),
                preampDb = -1.4f, bassBoost = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ROCK_LIVE, punch = 0.66f
            ), "funk pfunk slap bass clavinet horns groove"))

            add(register(genrePreset(
                id = "wg_dance_pop",
                title = "Dance-Pop & Eurodance",
                subtitle = "Club-ready kick drive, euphoric synth leads & big hooks",
                category = CAT_POP_VOCAL,
                bands = listOf(4.4f, 4.2f, 1.6f, -1.6f, -0.4f, 1.4f, 2.6f, 2.4f, 2.0f, 2.4f),
                preampDb = -1.5f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                sepMode = SoundSeparationMode.ELECTRONIC_EDM
            ), "dance pop eurodance club pop edm pop"))

            add(register(genrePreset(
                id = "wg_vocal_ballad",
                title = "Power Ballad & Piano Vocal",
                subtitle = "Front-row emotional vocals, grand piano resonance & soft air",
                category = CAT_POP_VOCAL,
                bands = listOf(1.6f, 2.2f, 1.0f, -1.2f, 0.6f, 2.2f, 3.0f, 1.8f, 1.2f, 1.8f),
                preampDb = -1.0f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                vocalFocus = 0.88f, sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "ballad piano vocal singer songwriter emotional love song"))

            add(register(genrePreset(
                id = "wg_acappella",
                title = "A Cappella & Vocal Harmony",
                subtitle = "Layered multi-voice separation, beatbox low-end & pure air",
                category = CAT_POP_VOCAL,
                bands = listOf(1.0f, 2.2f, 1.2f, -1.4f, 0.8f, 2.4f, 3.2f, 2.2f, 1.6f, 2.2f),
                preampDb = -1.0f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                spatialWidth = 1.24f, vocalFocus = 0.82f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "acappella a cappella vocal group beatbox harmony pentatonix"))

            add(register(genrePreset(
                id = "wg_choir_choral",
                title = "Choir & Cathedral Choral",
                subtitle = "Cathedral envelopment, warm baritone foundation & angelic highs",
                category = CAT_POP_VOCAL,
                bands = listOf(1.4f, 1.8f, 1.0f, -0.8f, 0.6f, 1.8f, 2.4f, 2.0f, 1.8f, 2.4f),
                preampDb = -1.0f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.MICRO_HAAS_360,
                spatialWidth = 1.36f, spatialRoomSize = 0.38f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "choir choral cathedral sacred gregorian chant vocal ensemble"))

            add(register(genrePreset(
                id = "wg_musical_broadway",
                title = "Musical Theatre & Broadway",
                subtitle = "Stage dialogue articulation, pit orchestra depth & grand finale",
                category = CAT_POP_VOCAL,
                bands = listOf(2.0f, 2.4f, 1.2f, -1.4f, 0.6f, 2.2f, 3.0f, 2.0f, 1.4f, 2.0f),
                preampDb = -1.1f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                vocalFocus = 0.84f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "broadway musical theatre showtunes stage soundtrack"))

            add(register(genrePreset(
                id = "wg_acoustic_pop",
                title = "Acoustic Pop & Unplugged",
                subtitle = "Crisp guitar pick attack, intimate vocal focus & natural body",
                category = CAT_POP_VOCAL,
                bands = listOf(1.4f, 2.2f, 1.2f, -1.4f, 0.6f, 2.0f, 2.6f, 2.0f, 1.6f, 2.0f),
                preampDb = -0.9f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                vocalFocus = 0.85f, sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "acoustic unplugged singer guitar coffeehouse folk pop"))

            add(register(genrePreset(
                id = "wg_bedroom_pop",
                title = "Bedroom Pop & Lo-Fi Vocal",
                subtitle = "Cozy tape warmth, soft low-mid glow & relaxed vocal texture",
                category = CAT_POP_VOCAL,
                bands = listOf(2.2f, 2.8f, 1.8f, 0.2f, 0.4f, 1.2f, 1.6f, 0.8f, 0.2f, 0.6f),
                preampDb = -0.9f,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "bedroom pop lofi indie chill soft tape"))

            add(register(genrePreset(
                id = "wg_chanson_europop",
                title = "Chanson & European Pop",
                subtitle = "Accordion/piano warmth, expressive narration & refined air",
                category = CAT_POP_VOCAL,
                bands = listOf(1.6f, 2.2f, 1.2f, -1.0f, 0.8f, 2.0f, 2.6f, 1.8f, 1.2f, 1.8f),
                preampDb = -0.9f, vocalClarity = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                vocalFocus = 0.84f, sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "chanson french italian schlager europop eurovision"))

            // =========================================================================
            // 3. HIP-HOP, RAP & R&B (17 Presets)
            // =========================================================================
            add(register(genrePreset(
                id = "wg_boom_bap",
                title = "Classic Boom Bap",
                subtitle = "Dusty MPC kick-snare thump, vinyl warmth & punchy rap vocal",
                category = CAT_HIPHOP_RNB,
                bands = listOf(4.0f, 4.8f, 2.4f, -1.2f, 0.4f, 1.8f, 2.4f, 1.6f, 1.0f, 1.2f),
                preampDb = -1.4f, bassBoost = true, vocalClarity = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                vocalFocus = 0.84f, sepMode = SoundSeparationMode.HIP_HOP_POP, punch = 0.68f
            ), "boom bap 90s hip hop old school rap mpc east coast"))

            add(register(genrePreset(
                id = "wg_modern_trap",
                title = "Modern Trap 808",
                subtitle = "Sub-octave 808 rumble, rolling hi-hat sparkle & crisp ad-libs",
                category = CAT_HIPHOP_RNB,
                bands = listOf(5.8f, 4.8f, 1.2f, -2.0f, -0.4f, 1.4f, 2.6f, 2.2f, 2.0f, 2.2f),
                preampDb = -1.8f, bassBoost = true, vocalClarity = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                vocalFocus = 0.80f, sepMode = SoundSeparationMode.HIP_HOP_POP, subExciter = 0.68f
            ), "trap 808 atlanta hip hop rap metro future travis"))

            add(register(genrePreset(
                id = "wg_uk_drill",
                title = "UK & NY Drill",
                subtitle = "Sliding 808 glides, dark piano mids & razor-sharp vocal flow",
                category = CAT_HIPHOP_RNB,
                bands = listOf(5.6f, 4.6f, 1.4f, -1.8f, 0.2f, 1.8f, 2.8f, 2.2f, 1.8f, 1.8f),
                preampDb = -1.8f, bassBoost = true, vocalClarity = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                vocalFocus = 0.82f, sepMode = SoundSeparationMode.HIP_HOP_POP, punch = 0.68f
            ), "drill uk drill ny drill brooklyn chicago 808 slide rap"))

            add(register(genrePreset(
                id = "wg_phonk_drift",
                title = "Phonk & Drift Phonk",
                subtitle = "Distorted cowbell bite, brutal sub-bass & Memphis grit",
                category = CAT_HIPHOP_RNB,
                bands = listOf(6.0f, 5.2f, 2.0f, -1.8f, 0.6f, 2.0f, 2.4f, 1.8f, 1.2f, 1.4f),
                preampDb = -1.9f, bassBoost = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                sepMode = SoundSeparationMode.ELECTRONIC_EDM, subExciter = 0.70f, punch = 0.70f
            ), "phonk drift phonk brazilian phonk cowbell memphis gym car"))

            add(register(genrePreset(
                id = "wg_lofi_hiphop",
                title = "Lo-Fi Hip-Hop Beats",
                subtitle = "Warm Rhodes chords, dusty vinyl bass & fatigue-free smooth highs",
                category = CAT_HIPHOP_RNB,
                bands = listOf(2.8f, 3.4f, 2.2f, 0.4f, 0.2f, 0.8f, 1.0f, 0.0f, -0.8f, -0.4f),
                preampDb = -1.0f,
                masterDsp = MasterDspMode.LATE_NIGHT_LOUDNESS, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "lofi lo-fi chillhop study beats jazzhop vinyl mellow"))

            add(register(genrePreset(
                id = "wg_desi_hiphop",
                title = "Desi Hip-Hop (DHH)",
                subtitle = "Hard-hitting 808/tabla punch & razor-clear Hindi/Urdu/Punjabi bars",
                category = CAT_HIPHOP_RNB,
                bands = listOf(5.0f, 4.6f, 1.8f, -1.8f, 0.2f, 1.8f, 2.8f, 2.0f, 1.6f, 1.8f),
                preampDb = -1.6f, bassBoost = true, vocalClarity = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                vocalFocus = 0.84f, sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "desi hip hop dhh indian rap divine krsna seedhe maut raftaar emiway"))

            add(register(genrePreset(
                id = "wg_gfunk_westcoast",
                title = "West Coast G-Funk",
                subtitle = "Smooth synth whistle, deep Moog bassline & laid-back bounce",
                category = CAT_HIPHOP_RNB,
                bands = listOf(4.8f, 4.4f, 2.0f, -1.2f, 0.0f, 1.4f, 2.2f, 1.8f, 1.4f, 1.8f),
                preampDb = -1.5f, bassBoost = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "west coast g-funk gfunk dre snoop tupac rap hip hop"))

            add(register(genrePreset(
                id = "wg_grime_uk",
                title = "UK Grime",
                subtitle = "140 BPM square-wave sub, rapid MC articulation & snappy snares",
                category = CAT_HIPHOP_RNB,
                bands = listOf(5.2f, 4.4f, 1.6f, -1.8f, 0.4f, 2.0f, 3.0f, 2.2f, 1.6f, 1.8f),
                preampDb = -1.7f, bassBoost = true, vocalClarity = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "grime uk rap london stormzy skepta mc 140"))

            add(register(genrePreset(
                id = "wg_cloud_rap",
                title = "Cloud Rap & Emo Rap",
                subtitle = "Hazy ambient synths, warm deep sub & intimate melodic vocals",
                category = CAT_HIPHOP_RNB,
                bands = listOf(4.6f, 4.0f, 1.4f, -1.4f, -0.2f, 1.4f, 2.2f, 1.8f, 1.6f, 2.2f),
                preampDb = -1.5f, bassBoost = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                spatialWidth = 1.28f, sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "cloud rap emo rap melodic trap ambient hip hop"))

            add(register(genrePreset(
                id = "wg_conscious_rap",
                title = "Conscious & Lyrical Rap",
                subtitle = "Front-and-center lyrics, jazz-sample warmth & tight kick",
                category = CAT_HIPHOP_RNB,
                bands = listOf(3.2f, 3.6f, 1.6f, -1.6f, 0.6f, 2.2f, 3.0f, 1.8f, 1.2f, 1.4f),
                preampDb = -1.3f, vocalClarity = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                vocalFocus = 0.86f, sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "conscious rap lyrical jazz rap kendrick cole nas hip hop"))

            add(register(genrePreset(
                id = "wg_contemporary_rnb",
                title = "Contemporary R&B",
                subtitle = "Silky falsetto air, deep velvety sub & wide lush pads",
                category = CAT_HIPHOP_RNB,
                bands = listOf(4.2f, 3.8f, 1.4f, -1.4f, 0.0f, 1.6f, 2.4f, 1.8f, 1.4f, 2.2f),
                preampDb = -1.4f, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                spatialWidth = 1.24f, vocalFocus = 0.82f, sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "rnb r&b rhythm blues contemporary weeknd sza frank ocean"))

            add(register(genrePreset(
                id = "wg_neo_soul",
                title = "Neo-Soul",
                subtitle = "Organic Rhodes warmth, deep pocket bass & smoky soul vocals",
                category = CAT_HIPHOP_RNB,
                bands = listOf(3.4f, 3.8f, 2.0f, -0.8f, 0.4f, 1.6f, 2.0f, 1.4f, 1.0f, 1.6f),
                preampDb = -1.2f, vocalClarity = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "neo soul neosoul erykah dangelo rhodes groove smooth"))

            add(register(genrePreset(
                id = "wg_classic_soul_motown",
                title = "Classic Soul & Motown",
                subtitle = "Warm upright/P-bass groove, brass horns & rich golden vocals",
                category = CAT_HIPHOP_RNB,
                bands = listOf(2.2f, 3.2f, 2.0f, -0.8f, 0.8f, 2.0f, 2.6f, 1.6f, 0.8f, 1.2f),
                preampDb = -1.1f, vocalClarity = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                vocalFocus = 0.84f, sepMode = SoundSeparationMode.ROCK_LIVE
            ), "soul motown 60s 70s aretha marvin stevie vintage"))

            add(register(genrePreset(
                id = "wg_gospel",
                title = "Gospel & Praise Choir",
                subtitle = "Hammond B3 organ warmth, full choir spread & soaring lead",
                category = CAT_HIPHOP_RNB,
                bands = listOf(2.6f, 3.0f, 1.6f, -1.0f, 0.6f, 2.0f, 2.8f, 2.0f, 1.6f, 2.2f),
                preampDb = -1.2f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                spatialWidth = 1.30f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "gospel praise worship church choir hammond organ"))

            add(register(genrePreset(
                id = "wg_quiet_storm",
                title = "Quiet Storm & Slow Jam",
                subtitle = "Midnight velvety bass, intimate whispered vocals & zero harshness",
                category = CAT_HIPHOP_RNB,
                bands = listOf(3.2f, 3.2f, 1.6f, -0.6f, 0.2f, 1.4f, 1.8f, 1.0f, 0.8f, 1.6f),
                preampDb = -1.1f, vocalClarity = true,
                masterDsp = MasterDspMode.LATE_NIGHT_LOUDNESS, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "quiet storm slow jam smooth rnb midnight romantic"))

            add(register(genrePreset(
                id = "wg_crunk_southern",
                title = "Southern Rap & Crunk",
                subtitle = "Trunk-rattling 808 bass, brass hits & hype chant clarity",
                category = CAT_HIPHOP_RNB,
                bands = listOf(5.8f, 5.2f, 2.0f, -1.8f, 0.0f, 1.4f, 2.4f, 2.0f, 1.6f, 1.8f),
                preampDb = -1.8f, bassBoost = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                sepMode = SoundSeparationMode.HIP_HOP_POP, subExciter = 0.68f
            ), "southern rap crunk dirty south hyphy bounce bass"))

            add(register(genrePreset(
                id = "wg_afro_rnb",
                title = "Alté & Afro-R&B",
                subtitle = "Log-drum bounce, silky afro vocals & warm acoustic percussion",
                category = CAT_HIPHOP_RNB,
                bands = listOf(4.2f, 4.0f, 1.8f, -1.4f, 0.2f, 1.6f, 2.4f, 1.8f, 1.4f, 2.0f),
                preampDb = -1.4f, bassBoost = true, vocalClarity = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "alte afro rnb tems wizkid smooth african r&b"))

            // =========================================================================
            // 4. ELECTRONIC & EDM (26 Presets)
            // =========================================================================
            add(register(genrePreset(
                id = "wg_house_classic",
                title = "House Music",
                subtitle = "Warm 909 kick pump, soulful piano chords & crisp open hats",
                category = CAT_ELECTRONIC,
                bands = listOf(4.4f, 4.4f, 1.8f, -1.4f, -0.2f, 1.2f, 2.2f, 2.4f, 2.0f, 2.2f),
                preampDb = -1.5f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                sepMode = SoundSeparationMode.ELECTRONIC_EDM
            ), "house music chicago house 909 club dance"))

            add(register(genrePreset(
                id = "wg_deep_house",
                title = "Deep House",
                subtitle = "Sub-rolling basslines, lush Rhodes pads & hypnotic groove",
                category = CAT_ELECTRONIC,
                bands = listOf(4.8f, 4.4f, 2.0f, -1.0f, -0.4f, 1.0f, 1.8f, 1.8f, 1.6f, 2.0f),
                preampDb = -1.5f, bassBoost = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                spatialWidth = 1.28f, sepMode = SoundSeparationMode.ELECTRONIC_EDM
            ), "deep house lounge ibiza sunset melodic house"))

            add(register(genrePreset(
                id = "wg_tech_house",
                title = "Tech House",
                subtitle = "Laser-tight kick/bass lock, snappy claps & percussive groove",
                category = CAT_ELECTRONIC,
                bands = listOf(4.6f, 4.6f, 1.8f, -1.8f, -0.2f, 1.4f, 2.6f, 2.6f, 2.0f, 2.0f),
                preampDb = -1.6f, bassBoost = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ELECTRONIC_EDM, punch = 0.70f
            ), "tech house fisher club minimal groovy dance"))

            add(register(genrePreset(
                id = "wg_progressive_house",
                title = "Progressive House",
                subtitle = "Euphoric festival supersaws, soaring builds & wide drop",
                category = CAT_ELECTRONIC,
                bands = listOf(4.6f, 4.0f, 1.4f, -1.6f, -0.4f, 1.2f, 2.4f, 2.8f, 2.4f, 2.6f),
                preampDb = -1.6f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.MICRO_HAAS_360,
                spatialWidth = 1.34f, sepMode = SoundSeparationMode.ELECTRONIC_EDM
            ), "progressive house festival avicii shm prydz euphoric"))

            add(register(genrePreset(
                id = "wg_techno_berlin",
                title = "Techno & Peak-Time",
                subtitle = "Warehouse rumble kick, industrial percussion & cavernous space",
                category = CAT_ELECTRONIC,
                bands = listOf(5.4f, 4.8f, 2.0f, -1.8f, -0.4f, 1.2f, 2.4f, 2.6f, 2.2f, 2.0f),
                preampDb = -1.7f, bassBoost = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                spatialWidth = 1.30f, sepMode = SoundSeparationMode.ELECTRONIC_EDM, punch = 0.72f
            ), "techno berlin detroit industrial warehouse peak time rave"))

            add(register(genrePreset(
                id = "wg_melodic_techno",
                title = "Melodic Techno & Afterlife",
                subtitle = "Hypnotic arpeggios, cinematic sub-bass & wide ethereal reverb",
                category = CAT_ELECTRONIC,
                bands = listOf(4.8f, 4.2f, 1.4f, -1.6f, -0.4f, 1.2f, 2.4f, 2.6f, 2.4f, 2.8f),
                preampDb = -1.6f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                spatialWidth = 1.34f, spatialDepth = 0.54f, sepMode = SoundSeparationMode.ELECTRONIC_EDM
            ), "melodic techno afterlife tale of us anyma hypnotic"))

            add(register(genrePreset(
                id = "wg_acid_techno",
                title = "Acid Techno & TB-303",
                subtitle = "Squelchy 303 resonance clarity, hard kick & razor hats",
                category = CAT_ELECTRONIC,
                bands = listOf(5.0f, 4.6f, 1.8f, -1.4f, 0.4f, 1.8f, 2.8f, 2.4f, 1.8f, 1.8f),
                preampDb = -1.6f, bassBoost = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ELECTRONIC_EDM
            ), "acid techno 303 acid house rave squelch"))

            add(register(genrePreset(
                id = "wg_trance_uplifting",
                title = "Trance & Uplifting",
                subtitle = "138 BPM rolling bass, wide supersaw arps & crystalline highs",
                category = CAT_ELECTRONIC,
                bands = listOf(4.4f, 4.0f, 1.4f, -1.6f, -0.4f, 1.4f, 2.6f, 3.0f, 2.6f, 3.0f),
                preampDb = -1.6f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.MICRO_HAAS_360,
                spatialWidth = 1.36f, sepMode = SoundSeparationMode.ELECTRONIC_EDM
            ), "trance uplifting vocal trance armin progressive 138"))

            add(register(genrePreset(
                id = "wg_psytrance",
                title = "Psytrance & Goa",
                subtitle = "Machine-gun rolling bassline, hypnotic stereo FX & psychedelic air",
                category = CAT_ELECTRONIC,
                bands = listOf(4.8f, 4.6f, 1.8f, -2.0f, -0.4f, 1.4f, 2.8f, 2.8f, 2.4f, 2.8f),
                preampDb = -1.6f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.MICRO_HAAS_360,
                spatialWidth = 1.38f, sepMode = SoundSeparationMode.ELECTRONIC_EDM, punch = 0.72f
            ), "psytrance goa forest psy progressive psy psychedelic"))

            add(register(genrePreset(
                id = "wg_dubstep",
                title = "Dubstep & Bass Music",
                subtitle = "Seismic sub-bass drops, growl midrange clarity & crisp snare",
                category = CAT_ELECTRONIC,
                bands = listOf(6.2f, 5.2f, 1.8f, -1.8f, 0.2f, 1.6f, 2.8f, 2.4f, 2.0f, 2.2f),
                preampDb = -1.9f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                sepMode = SoundSeparationMode.ELECTRONIC_EDM, subExciter = 0.72f, punch = 0.70f
            ), "dubstep brostep riddim wobble bass skrillex excision"))

            add(register(genrePreset(
                id = "wg_drum_and_bass",
                title = "Drum & Bass (DnB)",
                subtitle = "174 BPM reese sub-bass, lightning breakbeats & shimmering rides",
                category = CAT_ELECTRONIC,
                bands = listOf(5.2f, 4.6f, 1.6f, -1.8f, -0.2f, 1.4f, 2.6f, 2.8f, 2.4f, 2.6f),
                preampDb = -1.7f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ELECTRONIC_EDM, punch = 0.74f
            ), "drum and bass dnb neurofunk jump up 174 breakbeat"))

            add(register(genrePreset(
                id = "wg_liquid_dnb",
                title = "Liquid DnB & Atmospheric",
                subtitle = "Silky rolling sub, soulful pads & airy fast percussion",
                category = CAT_ELECTRONIC,
                bands = listOf(4.2f, 3.8f, 1.4f, -1.4f, -0.2f, 1.4f, 2.2f, 2.2f, 2.0f, 2.6f),
                preampDb = -1.4f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                spatialWidth = 1.32f, sepMode = SoundSeparationMode.ELECTRONIC_EDM
            ), "liquid dnb atmospheric drum bass chill dnb"))

            add(register(genrePreset(
                id = "wg_jungle",
                title = "Jungle & Amen Break",
                subtitle = "Chopped Amen break snap, heavyweight sub & reggae vocal echo",
                category = CAT_ELECTRONIC,
                bands = listOf(5.4f, 4.6f, 1.8f, -1.6f, 0.2f, 1.6f, 2.6f, 2.4f, 1.8f, 2.0f),
                preampDb = -1.7f, bassBoost = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ELECTRONIC_EDM, punch = 0.74f
            ), "jungle amen break old school rave breakcore"))

            add(register(genrePreset(
                id = "wg_uk_garage",
                title = "UK Garage & 2-Step",
                subtitle = "Shuffling 2-step hi-hats, bouncy sub-bass & chopped vocal hooks",
                category = CAT_ELECTRONIC,
                bands = listOf(4.6f, 4.2f, 1.6f, -1.6f, 0.0f, 1.6f, 2.6f, 2.4f, 2.0f, 2.2f),
                preampDb = -1.5f, bassBoost = true, vocalClarity = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ELECTRONIC_EDM
            ), "uk garage ukg 2-step speed garage bassline fred again"))

            add(register(genrePreset(
                id = "wg_future_bass",
                title = "Future Bass & Melodic Dub",
                subtitle = "Lush wide supersaw chords, huge sub drop & crystal vocal chops",
                category = CAT_ELECTRONIC,
                bands = listOf(5.2f, 4.4f, 1.4f, -1.8f, -0.4f, 1.4f, 2.6f, 2.8f, 2.4f, 2.8f),
                preampDb = -1.7f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.MICRO_HAAS_360,
                spatialWidth = 1.34f, sepMode = SoundSeparationMode.ELECTRONIC_EDM
            ), "future bass melodic dubstep flume illenium marshmello"))

            add(register(genrePreset(
                id = "wg_hardstyle",
                title = "Hardstyle & Hardcore",
                subtitle = "Massive distorted reverse-bass kick, soaring leads & tight highs",
                category = CAT_ELECTRONIC,
                bands = listOf(5.8f, 5.4f, 2.2f, -1.8f, 0.2f, 1.4f, 2.6f, 2.4f, 2.0f, 2.2f),
                preampDb = -1.9f, bassBoost = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                sepMode = SoundSeparationMode.ELECTRONIC_EDM, punch = 0.76f
            ), "hardstyle rawstyle hardcore gabber frenchcore uptempo 150"))

            add(register(genrePreset(
                id = "wg_synthwave",
                title = "Synthwave & Retrowave",
                subtitle = "Analog Juno warmth, punchy LinnDrum snare & neon wide stereo",
                category = CAT_ELECTRONIC,
                bands = listOf(3.8f, 4.0f, 1.8f, -1.2f, 0.0f, 1.4f, 2.4f, 2.2f, 2.0f, 2.6f),
                preampDb = -1.4f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                spatialWidth = 1.32f, sepMode = SoundSeparationMode.ELECTRONIC_EDM
            ), "synthwave retrowave outrun darksynth cyberpunk 80s neon"))

            add(register(genrePreset(
                id = "wg_ambient_drone",
                title = "Ambient & Space Drone",
                subtitle = "Infinite 360° soundscape, warm sub-pad & delicate upper shimmer",
                category = CAT_ELECTRONIC,
                bands = listOf(2.6f, 2.2f, 1.0f, -0.6f, -0.2f, 1.0f, 1.6f, 1.8f, 2.0f, 2.8f),
                preampDb = -1.0f, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.MICRO_HAAS_360,
                spatialWidth = 1.40f, spatialDepth = 0.62f, spatialRoomSize = 0.40f,
                sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "ambient drone space music brian eno dark ambient soundscape"))

            add(register(genrePreset(
                id = "wg_idm_glitch",
                title = "IDM, Glitch & Experimental",
                subtitle = "Micro-transient precision, wide binaural panning & deep sub",
                category = CAT_ELECTRONIC,
                bands = listOf(4.0f, 3.4f, 1.2f, -1.4f, 0.2f, 1.6f, 2.6f, 2.8f, 2.4f, 2.8f),
                preampDb = -1.4f, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                spatialWidth = 1.36f, sepMode = SoundSeparationMode.ELECTRONIC_EDM, punch = 0.72f
            ), "idm glitch experimental aphex twin autechre boards of canada"))

            add(register(genrePreset(
                id = "wg_downtempo_triphop",
                title = "Trip-Hop & Downtempo",
                subtitle = "Deep cavernous dub-bass, smoky vocals & cinematic vinyl texture",
                category = CAT_ELECTRONIC,
                bands = listOf(4.6f, 4.2f, 1.8f, -1.0f, 0.0f, 1.4f, 2.0f, 1.6f, 1.2f, 1.8f),
                preampDb = -1.4f, bassBoost = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                spatialWidth = 1.28f, sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "trip hop triphop downtempo massive attack portishead chillout"))

            add(register(genrePreset(
                id = "wg_vaporwave",
                title = "Vaporwave & Chillwave",
                subtitle = "Dreamy slowed analog tape warmth, soft highs & wide chorus",
                category = CAT_ELECTRONIC,
                bands = listOf(3.0f, 3.4f, 2.0f, 0.4f, 0.0f, 1.0f, 1.4f, 0.8f, 0.6f, 1.4f),
                preampDb = -1.1f,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                spatialWidth = 1.34f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "vaporwave chillwave future funk mallsoft aesthetic slowed reverb"))

            add(register(genrePreset(
                id = "wg_big_room",
                title = "Big Room & Festival EDM",
                subtitle = "Arena-sized kick boom, massive lead drop & crowd energy",
                category = CAT_ELECTRONIC,
                bands = listOf(5.6f, 5.0f, 1.8f, -1.8f, -0.4f, 1.2f, 2.4f, 2.8f, 2.4f, 2.6f),
                preampDb = -1.8f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                spatialWidth = 1.34f, sepMode = SoundSeparationMode.ELECTRONIC_EDM
            ), "big room edm festival electro house tomorrowland martin garrix"))

            add(register(genrePreset(
                id = "wg_breakbeat",
                title = "Breakbeat & Big Beat",
                subtitle = "Punchy funky drum breaks, acid basslines & wide stereo FX",
                category = CAT_ELECTRONIC,
                bands = listOf(4.4f, 4.6f, 2.0f, -1.4f, 0.2f, 1.6f, 2.6f, 2.4f, 1.8f, 2.0f),
                preampDb = -1.5f, bassBoost = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ELECTRONIC_EDM, punch = 0.72f
            ), "breakbeat big beat prodigy chemical brothers nu skool breaks"))

            add(register(genrePreset(
                id = "wg_electro_swing",
                title = "Electro Swing",
                subtitle = "Vintage brass horn bite, modern house kick & playful clarity",
                category = CAT_ELECTRONIC,
                bands = listOf(3.8f, 4.0f, 1.8f, -1.2f, 0.6f, 1.8f, 2.6f, 2.2f, 1.6f, 2.0f),
                preampDb = -1.4f, bassBoost = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.ELECTRONIC_EDM
            ), "electro swing caravan palace vintage jazz dance"))

            add(register(genrePreset(
                id = "wg_chiptune_8bit",
                title = "Chiptune & 8-Bit Synth",
                subtitle = "De-harshed square-wave leads, punchy triangle bass & crisp bleeps",
                category = CAT_ELECTRONIC,
                bands = listOf(3.2f, 3.6f, 1.6f, -1.0f, 0.2f, 1.2f, 1.8f, 1.0f, 0.8f, 1.4f),
                preampDb = -1.2f,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ELECTRONIC_EDM
            ), "chiptune 8-bit 16-bit retro gamebit nes gameboy synth"))

            add(register(genrePreset(
                id = "wg_minimal_microhouse",
                title = "Minimal & Microhouse",
                subtitle = "Surgical sub-pulse, crisp micro-clicks & ultra-clean headroom",
                category = CAT_ELECTRONIC,
                bands = listOf(4.2f, 3.8f, 1.4f, -1.6f, -0.2f, 1.2f, 2.2f, 2.4f, 2.2f, 2.4f),
                preampDb = -1.4f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ELECTRONIC_EDM
            ), "minimal techno microhouse rominimal deep minimal"))

            // =========================================================================
            // 5. ROCK & METAL (24 Presets)
            // =========================================================================
            add(register(genrePreset(
                id = "wg_classic_rock",
                title = "Classic Rock",
                subtitle = "Warm Marshall tube crunch, punchy drums & golden era vocals",
                category = CAT_ROCK_METAL,
                bands = listOf(2.6f, 3.4f, 2.0f, -0.8f, 0.8f, 1.8f, 2.4f, 1.8f, 1.2f, 1.6f),
                preampDb = -1.2f, vocalClarity = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.ROCK_LIVE
            ), "classic rock 70s 80s led zeppelin queen pink floyd acdc guitar"))

            add(register(genrePreset(
                id = "wg_hard_rock",
                title = "Hard Rock & Arena Rock",
                subtitle = "Thick guitar riffs, explosive snare slam & stadium scale",
                category = CAT_ROCK_METAL,
                bands = listOf(3.4f, 4.0f, 2.2f, -1.2f, 0.8f, 2.0f, 2.6f, 2.0f, 1.4f, 1.8f),
                preampDb = -1.4f, bassBoost = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                spatialWidth = 1.26f, sepMode = SoundSeparationMode.ROCK_LIVE, punch = 0.68f
            ), "hard rock arena rock stadium rock guns n roses foo fighters"))

            add(register(genrePreset(
                id = "wg_alt_rock",
                title = "Alternative Rock",
                subtitle = "Balanced crunchy guitars, warm bass guitar & clear lead vocals",
                category = CAT_ROCK_METAL,
                bands = listOf(2.8f, 3.4f, 1.8f, -1.2f, 0.6f, 1.8f, 2.4f, 1.8f, 1.4f, 1.8f),
                preampDb = -1.2f, vocalClarity = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ROCK_LIVE
            ), "alternative rock alt rock 90s 2000s radiohead muse coldplay"))

            add(register(genrePreset(
                id = "wg_indie_rock",
                title = "Indie & Garage Rock",
                subtitle = "Raw bright guitars, snappy live room drums & upfront vocals",
                category = CAT_ROCK_METAL,
                bands = listOf(2.2f, 3.0f, 1.8f, -1.0f, 0.8f, 2.0f, 2.6f, 2.0f, 1.4f, 1.8f),
                preampDb = -1.1f, vocalClarity = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.ROCK_LIVE
            ), "indie rock garage rock arctic monkeys strokes britpop"))

            add(register(genrePreset(
                id = "wg_punk_rock",
                title = "Punk Rock & Pop Punk",
                subtitle = "Fast palm-muted guitars, tight snare attack & non-fatiguing cymbals",
                category = CAT_ROCK_METAL,
                bands = listOf(3.0f, 3.8f, 2.2f, -1.4f, 0.8f, 2.0f, 2.6f, 1.8f, 1.2f, 1.4f),
                preampDb = -1.3f,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ROCK_LIVE, punch = 0.70f
            ), "punk rock pop punk skate punk green day blink ramones hardcore punk"))

            add(register(genrePreset(
                id = "wg_post_punk",
                title = "Post-Punk & Goth Rock",
                subtitle = "Chorus-drenched bass guitar, atmospheric guitars & deep baritone",
                category = CAT_ROCK_METAL,
                bands = listOf(3.0f, 3.6f, 2.0f, -1.0f, 0.4f, 1.6f, 2.2f, 1.8f, 1.6f, 2.0f),
                preampDb = -1.2f,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                spatialWidth = 1.28f, sepMode = SoundSeparationMode.ROCK_LIVE
            ), "post punk goth darkwave joy division cure molchat doma"))

            add(register(genrePreset(
                id = "wg_grunge",
                title = "Grunge",
                subtitle = "Heavy fuzz guitars, raw Seattle drum punch & gritty vocal presence",
                category = CAT_ROCK_METAL,
                bands = listOf(3.4f, 4.0f, 2.4f, -1.0f, 0.8f, 1.8f, 2.2f, 1.4f, 0.8f, 1.2f),
                preampDb = -1.4f, bassBoost = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.ROCK_LIVE
            ), "grunge nirvana soundgarden pearl jam alice in chains seattle"))

            add(register(genrePreset(
                id = "wg_shoegaze",
                title = "Shoegaze",
                subtitle = "Wall-of-sound fuzz separation, dreamy vocal lift & silky air",
                category = CAT_ROCK_METAL,
                bands = listOf(2.8f, 3.2f, 1.6f, -1.4f, 0.2f, 1.6f, 2.4f, 2.0f, 1.8f, 2.4f),
                preampDb = -1.3f, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.MICRO_HAAS_360,
                spatialWidth = 1.34f, sepMode = SoundSeparationMode.ROCK_LIVE
            ), "shoegaze my bloody valentine slowdive deftones wall of sound"))

            add(register(genrePreset(
                id = "wg_prog_rock",
                title = "Progressive Rock",
                subtitle = "Wide dynamic range, intricate synth-guitar separation & clean bass",
                category = CAT_ROCK_METAL,
                bands = listOf(2.4f, 2.8f, 1.4f, -1.0f, 0.6f, 1.6f, 2.4f, 2.2f, 1.8f, 2.4f),
                preampDb = -1.1f, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                spatialWidth = 1.30f, sepMode = SoundSeparationMode.ROCK_LIVE
            ), "progressive rock prog rock tool king crimson rush yes pink floyd"))

            add(register(genrePreset(
                id = "wg_psychedelic_rock",
                title = "Psychedelic Rock",
                subtitle = "Swirling 360° guitar phasing, warm organ & vintage tape body",
                category = CAT_ROCK_METAL,
                bands = listOf(2.6f, 3.2f, 1.8f, -0.8f, 0.6f, 1.6f, 2.2f, 2.0f, 1.8f, 2.2f),
                preampDb = -1.2f,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.MICRO_HAAS_360,
                spatialWidth = 1.34f, sepMode = SoundSeparationMode.ROCK_LIVE
            ), "psychedelic rock psych rock tame impala hendrix doors acid rock"))

            add(register(genrePreset(
                id = "wg_blues_rock",
                title = "Blues Rock & Southern",
                subtitle = "Creamy tube overdrive, slide guitar presence & tight groove",
                category = CAT_ROCK_METAL,
                bands = listOf(2.4f, 3.2f, 2.0f, -0.6f, 1.0f, 2.0f, 2.4f, 1.6f, 1.0f, 1.4f),
                preampDb = -1.1f,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.ROCK_LIVE
            ), "blues rock southern rock srv clapton lynyrd skynyrd guitar"))

            add(register(genrePreset(
                id = "wg_post_rock",
                title = "Post-Rock & Instrumental",
                subtitle = "Cinematic crescendo depth, twinkling delay guitars & deep toms",
                category = CAT_ROCK_METAL,
                bands = listOf(2.8f, 3.0f, 1.4f, -1.0f, 0.4f, 1.4f, 2.2f, 2.2f, 2.0f, 2.6f),
                preampDb = -1.2f, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                spatialWidth = 1.34f, spatialDepth = 0.56f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "post rock post-rock explosions in the sky mogwai instrumental math rock"))

            add(register(genrePreset(
                id = "wg_heavy_metal",
                title = "Heavy Metal",
                subtitle = "Roaring dual guitars, double-kick punch & soaring metal vocals",
                category = CAT_ROCK_METAL,
                bands = listOf(3.8f, 4.2f, 1.8f, -1.6f, 0.4f, 1.8f, 2.8f, 2.4f, 1.6f, 2.0f),
                preampDb = -1.5f, bassBoost = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ROCK_LIVE, punch = 0.72f
            ), "heavy metal iron maiden judas priest black sabbath metallica"))

            add(register(genrePreset(
                id = "wg_thrash_metal",
                title = "Thrash Metal",
                subtitle = "Ultra-tight palm-mute chugs, crisp double-bass click & zero mud",
                category = CAT_ROCK_METAL,
                bands = listOf(3.6f, 4.4f, 1.6f, -2.0f, 0.2f, 1.8f, 3.0f, 2.6f, 1.8f, 2.0f),
                preampDb = -1.5f,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ROCK_LIVE, punch = 0.76f
            ), "thrash metal slayer megadeth anthrax speed metal"))

            add(register(genrePreset(
                id = "wg_death_metal",
                title = "Death Metal & Melodeath",
                subtitle = "Articulate blast beats, tight low-end chug & clear growl mids",
                category = CAT_ROCK_METAL,
                bands = listOf(4.2f, 4.4f, 1.4f, -2.2f, 0.6f, 2.0f, 2.8f, 2.2f, 1.4f, 1.8f),
                preampDb = -1.6f, bassBoost = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ROCK_LIVE, punch = 0.76f
            ), "death metal melodeath technical death brutal death blast beats"))

            add(register(genrePreset(
                id = "wg_black_metal",
                title = "Black Metal & Atmospheric",
                subtitle = "De-harshed tremolo guitars, frosty atmosphere & audible kick",
                category = CAT_ROCK_METAL,
                bands = listOf(3.4f, 3.6f, 1.6f, -1.4f, 0.4f, 1.4f, 1.8f, 1.2f, 0.8f, 1.4f),
                preampDb = -1.3f,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                spatialWidth = 1.30f, sepMode = SoundSeparationMode.ROCK_LIVE
            ), "black metal atmospheric black dsbm tremolo"))

            add(register(genrePreset(
                id = "wg_doom_sludge",
                title = "Doom, Stoner & Sludge Metal",
                subtitle = "Seismic downtuned fuzz riffs, colossal bass weight & warm mids",
                category = CAT_ROCK_METAL,
                bands = listOf(5.2f, 4.8f, 2.6f, -0.8f, 0.4f, 1.4f, 2.0f, 1.2f, 0.8f, 1.2f),
                preampDb = -1.7f, bassBoost = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.ROCK_LIVE, subExciter = 0.64f
            ), "doom metal stoner rock sludge desert rock fuzz downtuned"))

            add(register(genrePreset(
                id = "wg_power_metal",
                title = "Power & Symphonic Metal",
                subtitle = "Soaring operatic vocals, heroic choir/strings & galloping drums",
                category = CAT_ROCK_METAL,
                bands = listOf(3.4f, 3.8f, 1.4f, -1.6f, 0.4f, 2.0f, 2.8f, 2.4f, 2.0f, 2.6f),
                preampDb = -1.4f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                spatialWidth = 1.32f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "power metal symphonic metal nightwish dragonforce sabaton"))

            add(register(genrePreset(
                id = "wg_metalcore",
                title = "Metalcore & Deathcore",
                subtitle = "Bone-shaking breakdown sub-drops, crisp djent guitars & clean chorus",
                category = CAT_ROCK_METAL,
                bands = listOf(4.8f, 4.6f, 1.4f, -2.0f, 0.2f, 1.8f, 3.0f, 2.4f, 1.8f, 2.2f),
                preampDb = -1.7f, bassBoost = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ROCK_LIVE, punch = 0.76f
            ), "metalcore deathcore post-hardcore breakdown bmth spiritbox"))

            add(register(genrePreset(
                id = "wg_nu_metal",
                title = "Nu Metal & Rap Rock",
                subtitle = "Drop-tuned groove bass, turntable scratch bite & fierce vocals",
                category = CAT_ROCK_METAL,
                bands = listOf(4.8f, 4.6f, 1.8f, -1.8f, 0.4f, 1.8f, 2.8f, 2.2f, 1.6f, 1.8f),
                preampDb = -1.6f, bassBoost = true, vocalClarity = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                sepMode = SoundSeparationMode.ROCK_LIVE
            ), "nu metal linkin park slipknot korn limp bizkit deftones rap rock"))

            add(register(genrePreset(
                id = "wg_djent_prog_metal",
                title = "Djent & Prog Metal",
                subtitle = "8-string sub articulation, surgical gate punch & stereo leads",
                category = CAT_ROCK_METAL,
                bands = listOf(4.4f, 4.2f, 1.2f, -2.2f, 0.6f, 2.0f, 3.0f, 2.6f, 1.8f, 2.2f),
                preampDb = -1.6f,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ROCK_LIVE, punch = 0.76f
            ), "djent progressive metal meshuggah periphery polyphia 8-string"))

            add(register(genrePreset(
                id = "wg_folk_rock",
                title = "Folk Rock & Heartland",
                subtitle = "Strummed acoustic body, storytelling vocals & warm harmonica",
                category = CAT_ROCK_METAL,
                bands = listOf(1.8f, 2.6f, 1.4f, -1.2f, 0.8f, 2.0f, 2.6f, 1.8f, 1.4f, 1.8f),
                preampDb = -1.0f, vocalClarity = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                vocalFocus = 0.84f, sepMode = SoundSeparationMode.ROCK_LIVE
            ), "folk rock bob dylan fleetwood mac mumford heartland"))

            add(register(genrePreset(
                id = "wg_surf_rockabilly",
                title = "Surf Rock & Rockabilly",
                subtitle = "Spring-reverb twang guitars, slap upright bass & crisp snare",
                category = CAT_ROCK_METAL,
                bands = listOf(2.0f, 3.0f, 1.8f, -1.0f, 0.8f, 2.0f, 2.8f, 2.2f, 1.6f, 2.0f),
                preampDb = -1.1f,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.ROCK_LIVE
            ), "surf rock rockabilly 50s elvis twang reverb"))

            add(register(genrePreset(
                id = "wg_jrock_visual",
                title = "J-Rock & Anime Rock",
                subtitle = "High-energy dual guitars, bright basslines & clear soaring vocals",
                category = CAT_ROCK_METAL,
                bands = listOf(3.0f, 3.6f, 1.6f, -1.6f, 0.6f, 2.0f, 2.8f, 2.4f, 1.8f, 2.2f),
                preampDb = -1.3f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ROCK_LIVE
            ), "jrock j-rock japanese rock anime rock visual kei one ok rock"))

            // =========================================================================
            // 6. JAZZ & BLUES (16 Presets)
            // =========================================================================
            add(register(genrePreset(
                id = "wg_bebop_hardbop",
                title = "Bebop & Hard Bop Jazz",
                subtitle = "Woody upright bass, brassy horn clarity & shimmering ride cymbal",
                category = CAT_JAZZ_BLUES,
                bands = listOf(1.6f, 2.6f, 1.6f, -0.8f, 0.6f, 1.8f, 2.4f, 2.0f, 1.8f, 2.4f),
                preampDb = -1.0f, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                spatialWidth = 1.24f, sepMode = SoundSeparationMode.ROCK_LIVE
            ), "bebop hard bop jazz trumpet saxophone miles coltrane blue note"))

            add(register(genrePreset(
                id = "wg_cool_modal_jazz",
                title = "Cool & Modal Jazz",
                subtitle = "Velvety muted trumpet, warm club room acoustics & intimate brushes",
                category = CAT_JAZZ_BLUES,
                bands = listOf(1.8f, 2.4f, 1.4f, -0.6f, 0.4f, 1.4f, 1.8f, 1.6f, 1.6f, 2.2f),
                preampDb = -0.9f,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                spatialWidth = 1.26f, spatialRoomSize = 0.28f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "cool jazz modal jazz kind of blue lounge quartet acoustic jazz"))

            add(register(genrePreset(
                id = "wg_smooth_jazz",
                title = "Smooth Jazz & Lounge",
                subtitle = "Silky soprano sax, lush electric piano & round effortless bass",
                category = CAT_JAZZ_BLUES,
                bands = listOf(2.8f, 3.2f, 1.6f, -0.8f, 0.2f, 1.4f, 2.0f, 1.6f, 1.4f, 2.0f),
                preampDb = -1.1f, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "smooth jazz lounge saxophone coffee elevator chill jazz"))

            add(register(genrePreset(
                id = "wg_jazz_fusion",
                title = "Jazz Fusion & Funk Jazz",
                subtitle = "Virtuoso bass articulation, crisp Rhodes & dynamic drum transients",
                category = CAT_JAZZ_BLUES,
                bands = listOf(3.0f, 3.6f, 1.8f, -1.2f, 0.6f, 1.8f, 2.6f, 2.2f, 1.8f, 2.2f),
                preampDb = -1.2f,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ROCK_LIVE, punch = 0.66f
            ), "jazz fusion snarky puppy weather report casiopea funk jazz"))

            add(register(genrePreset(
                id = "wg_swing_bigband",
                title = "Swing & Big Band",
                subtitle = "Full brass section spread, punchy upright walking bass & Sinatra voice",
                category = CAT_JAZZ_BLUES,
                bands = listOf(1.8f, 2.8f, 1.6f, -1.0f, 0.8f, 2.0f, 2.6f, 2.0f, 1.6f, 2.0f),
                preampDb = -1.1f, vocalClarity = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                spatialWidth = 1.30f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "swing big band sinatra ellington jazz orchestra brass"))

            add(register(genrePreset(
                id = "wg_vocal_jazz",
                title = "Vocal Jazz & Standards",
                subtitle = "Front-table crooner warmth, intimate breaths & soft piano halo",
                category = CAT_JAZZ_BLUES,
                bands = listOf(1.4f, 2.2f, 1.2f, -1.2f, 0.6f, 2.2f, 2.8f, 1.8f, 1.4f, 2.0f),
                preampDb = -0.9f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                vocalFocus = 0.88f, sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "vocal jazz standards ella fitzgerald billie holiday norah jones crooner"))

            add(register(genrePreset(
                id = "wg_acid_jazz",
                title = "Acid Jazz & Nu-Jazz",
                subtitle = "Groovy hip-hop drums, funky Hammond organ & crisp brass",
                category = CAT_JAZZ_BLUES,
                bands = listOf(3.8f, 4.0f, 2.0f, -1.2f, 0.4f, 1.6f, 2.4f, 2.0f, 1.6f, 2.0f),
                preampDb = -1.4f, bassBoost = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "acid jazz nu jazz jamiroquai groove jazz hip hop"))

            add(register(genrePreset(
                id = "wg_gypsy_jazz",
                title = "Gypsy Jazz & Manouche",
                subtitle = "Percussive Selmer acoustic guitars, lively violin & natural wood",
                category = CAT_JAZZ_BLUES,
                bands = listOf(1.0f, 2.2f, 1.4f, -1.2f, 0.8f, 2.0f, 2.8f, 2.2f, 1.6f, 2.0f),
                preampDb = -0.9f, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "gypsy jazz manouche django reinhardt acoustic swing violin"))

            add(register(genrePreset(
                id = "wg_latin_jazz",
                title = "Latin & Afro-Cuban Jazz",
                subtitle = "Crisp timbales/congas, bright piano montuno & horn punch",
                category = CAT_JAZZ_BLUES,
                bands = listOf(2.4f, 3.2f, 1.8f, -1.2f, 0.6f, 1.8f, 2.6f, 2.4f, 1.8f, 2.2f),
                preampDb = -1.2f, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ROCK_LIVE
            ), "latin jazz afro cuban conga timbales brass jazz"))

            add(register(genrePreset(
                id = "wg_free_avant_jazz",
                title = "Free & Avant-Garde Jazz",
                subtitle = "Uncolored dynamic detail, wide acoustic stage & smooth horns",
                category = CAT_JAZZ_BLUES,
                bands = listOf(1.2f, 1.8f, 1.0f, -0.6f, 0.4f, 1.2f, 1.8f, 1.6f, 1.4f, 2.0f),
                preampDb = -0.8f,
                masterDsp = MasterDspMode.REFERENCE_LINEAR, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                spatialWidth = 1.28f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "free jazz avant garde spiritual jazz experimental"))

            add(register(genrePreset(
                id = "wg_delta_acoustic_blues",
                title = "Delta & Acoustic Blues",
                subtitle = "Raw resonator slide guitar, foot-stomp body & soulful grit",
                category = CAT_JAZZ_BLUES,
                bands = listOf(1.4f, 2.4f, 1.8f, -0.8f, 1.0f, 2.2f, 2.6f, 1.6f, 1.0f, 1.4f),
                preampDb = -0.9f, vocalClarity = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                vocalFocus = 0.84f, sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "delta blues acoustic blues country blues robert johnson slide guitar"))

            add(register(genrePreset(
                id = "wg_chicago_electric_blues",
                title = "Chicago Electric Blues",
                subtitle = "Warm Fender tube guitar, wailing harmonica & shuffle bass",
                category = CAT_JAZZ_BLUES,
                bands = listOf(2.4f, 3.2f, 2.0f, -0.8f, 1.0f, 2.0f, 2.6f, 1.6f, 1.0f, 1.4f),
                preampDb = -1.1f, vocalClarity = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.ROCK_LIVE
            ), "chicago blues electric blues muddy waters bb king harmonica guitar"))

            add(register(genrePreset(
                id = "wg_soul_blues",
                title = "Soul Blues & R&B Blues",
                subtitle = "Deep warm organ, soulful raspy vocals & brass stabs",
                category = CAT_JAZZ_BLUES,
                bands = listOf(2.6f, 3.2f, 1.8f, -1.0f, 0.8f, 2.0f, 2.6f, 1.6f, 1.2f, 1.6f),
                preampDb = -1.1f, vocalClarity = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "soul blues rhythm blues modern blues"))

            add(register(genrePreset(
                id = "wg_ragtime_stride",
                title = "Ragtime & Stride Piano",
                subtitle = "Crisp upright honky-tonk piano attack & vintage parlor warmth",
                category = CAT_JAZZ_BLUES,
                bands = listOf(1.0f, 2.0f, 1.6f, -0.8f, 1.0f, 2.0f, 2.6f, 1.8f, 1.2f, 1.6f),
                preampDb = -0.9f,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "ragtime stride piano scott joplin vintage jazz"))

            add(register(genrePreset(
                id = "wg_boogie_woogie",
                title = "Boogie-Woogie & Jump Blues",
                subtitle = "Rolling left-hand bass piano, honking sax & lively swing",
                category = CAT_JAZZ_BLUES,
                bands = listOf(2.4f, 3.4f, 2.0f, -1.0f, 0.8f, 2.0f, 2.6f, 1.8f, 1.2f, 1.6f),
                preampDb = -1.1f,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ROCK_LIVE
            ), "boogie woogie jump blues swing piano sax"))

            add(register(genrePreset(
                id = "wg_dark_noir_jazz",
                title = "Dark Noir Jazz",
                subtitle = "Rainy-night sax, cavernous bass decay & velvety midnight tone",
                category = CAT_JAZZ_BLUES,
                bands = listOf(2.8f, 2.8f, 1.6f, -0.6f, 0.2f, 1.2f, 1.8f, 1.2f, 1.2f, 1.8f),
                preampDb = -1.0f,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                spatialWidth = 1.30f, spatialRoomSize = 0.34f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "noir dark jazz doom jazz midnight detective saxophone"))

            // =========================================================================
            // 7. CLASSICAL, ORCHESTRAL & SOUNDTRACK (14 Presets)
            // =========================================================================
            add(register(genrePreset(
                id = "wg_symphony_orchestra",
                title = "Symphony Orchestra",
                subtitle = "Wide concert-hall soundstage, timpani weight & silk violins",
                category = CAT_CLASSICAL,
                bands = listOf(2.2f, 2.4f, 1.2f, -0.6f, 0.2f, 1.2f, 2.0f, 2.2f, 2.0f, 2.6f),
                preampDb = -1.1f, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                spatialWidth = 1.36f, spatialDepth = 0.56f, spatialRoomSize = 0.34f,
                sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "symphony orchestra classical beethoven mozart mahler philharmonic"))

            add(register(genrePreset(
                id = "wg_baroque",
                title = "Baroque & Harpsichord",
                subtitle = "Articulate harpsichord plucks, crisp strings & intimate hall",
                category = CAT_CLASSICAL,
                bands = listOf(0.8f, 1.4f, 1.0f, -0.8f, 0.6f, 1.8f, 2.6f, 2.4f, 2.0f, 2.4f),
                preampDb = -0.8f, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                spatialWidth = 1.26f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "baroque bach vivaldi handel harpsichord baroque orchestra"))

            add(register(genrePreset(
                id = "wg_romantic_classical",
                title = "Romantic Era Classical",
                subtitle = "Lush cello/brass swells, warm hall bloom & expressive dynamics",
                category = CAT_CLASSICAL,
                bands = listOf(2.4f, 2.8f, 1.6f, -0.4f, 0.4f, 1.4f, 2.0f, 2.0f, 1.8f, 2.4f),
                preampDb = -1.1f, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                spatialWidth = 1.34f, spatialRoomSize = 0.34f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "romantic classical chopin tchaikovsky rachmaninoff brahms debussy"))

            add(register(genrePreset(
                id = "wg_chamber_music",
                title = "Chamber Music & Quartet",
                subtitle = "Pinpoint string quartet placement & natural wooden resonance",
                category = CAT_CLASSICAL,
                bands = listOf(1.0f, 1.8f, 1.2f, -0.8f, 0.6f, 1.6f, 2.2f, 2.0f, 1.8f, 2.2f),
                preampDb = -0.8f, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                spatialWidth = 1.24f, spatialRoomSize = 0.24f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "chamber music string quartet quintet acoustic classical"))

            add(register(genrePreset(
                id = "wg_solo_piano",
                title = "Solo Grand Piano",
                subtitle = "Rich wooden soundboard lows, hammer clarity & crystalline decay",
                category = CAT_CLASSICAL,
                bands = listOf(1.6f, 2.2f, 1.4f, -0.8f, 0.6f, 1.6f, 2.2f, 2.0f, 1.6f, 2.2f),
                preampDb = -0.9f, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                spatialWidth = 1.22f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "piano solo grand piano chopin einaudi yiruma neoclassical"))

            add(register(genrePreset(
                id = "wg_violin_strings",
                title = "Violin & String Ensemble",
                subtitle = "Silky bow rosin detail without harshness & resonant string body",
                category = CAT_CLASSICAL,
                bands = listOf(1.0f, 1.8f, 1.2f, -0.8f, 0.6f, 1.8f, 2.4f, 1.8f, 1.6f, 2.4f),
                preampDb = -0.8f, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "violin viola strings concerto solo strings paganini"))

            add(register(genrePreset(
                id = "wg_cello_low_strings",
                title = "Solo Cello & Contrabass",
                subtitle = "Deep resonant wood chest, smooth bow texture & hall warmth",
                category = CAT_CLASSICAL,
                bands = listOf(2.4f, 3.0f, 2.0f, -0.4f, 0.6f, 1.4f, 1.8f, 1.4f, 1.2f, 1.8f),
                preampDb = -1.0f,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "cello contrabass double bass bach suites low strings"))

            add(register(genrePreset(
                id = "wg_opera_aria",
                title = "Opera & Classical Aria",
                subtitle = "Commanding soprano/tenor projection & grand opera house pit",
                category = CAT_CLASSICAL,
                bands = listOf(1.6f, 2.0f, 1.0f, -1.0f, 0.6f, 2.2f, 3.0f, 2.0f, 1.6f, 2.2f),
                preampDb = -1.0f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                spatialWidth = 1.32f, vocalFocus = 0.86f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "opera aria pavarotti puccini verdi soprano tenor classical vocal"))

            add(register(genrePreset(
                id = "wg_pipe_organ",
                title = "Cathedral Pipe Organ",
                subtitle = "Floor-shaking 32Hz pedal pipes & majestic cathedral shimmer",
                category = CAT_CLASSICAL,
                bands = listOf(5.0f, 4.2f, 2.0f, -0.6f, 0.2f, 1.4f, 2.0f, 2.0f, 2.0f, 2.6f),
                preampDb = -1.6f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.MICRO_HAAS_360,
                spatialWidth = 1.40f, spatialRoomSize = 0.42f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "pipe organ church organ cathedral bach toccata"))

            add(register(genrePreset(
                id = "wg_film_score_epic",
                title = "Epic Film Score & Trailer",
                subtitle = "Hans Zimmer sub-braams, thunderous taiko & 360° brass orchestra",
                category = CAT_CLASSICAL,
                bands = listOf(4.8f, 4.2f, 1.8f, -1.6f, 0.2f, 1.6f, 2.6f, 2.4f, 1.8f, 2.6f),
                preampDb = -1.6f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CINEMA_SURROUND, betaDsp = BetaDspMode.MICRO_HAAS_360,
                spatialWidth = 1.38f, spatialDepth = 0.60f, spatialRoomSize = 0.36f,
                sepMode = SoundSeparationMode.CINEMA_SPATIAL, subExciter = 0.62f
            ), "film score soundtrack ost hans zimmer epic trailer movie music bgm"))

            add(register(genrePreset(
                id = "wg_anime_ost",
                title = "Anime OST & Symphonic",
                subtitle = "Emotional piano-strings, crisp rock drums & dramatic chorus",
                category = CAT_CLASSICAL,
                bands = listOf(3.0f, 3.2f, 1.4f, -1.4f, 0.4f, 1.8f, 2.8f, 2.4f, 2.0f, 2.6f),
                preampDb = -1.3f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                spatialWidth = 1.32f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "anime ost soundtrack sawano hisaishi ghibli naruto aot"))

            add(register(genrePreset(
                id = "wg_vgm_orchestral",
                title = "Video Game Soundtrack",
                subtitle = "Heroic orchestral themes, synth bass depth & crystal melody",
                category = CAT_CLASSICAL,
                bands = listOf(3.6f, 3.4f, 1.4f, -1.4f, 0.2f, 1.6f, 2.6f, 2.4f, 2.0f, 2.6f),
                preampDb = -1.4f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CINEMA_SURROUND, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                spatialWidth = 1.34f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "video game soundtrack vgm ost final fantasy zelda elden ring skyrim"))

            add(register(genrePreset(
                id = "wg_neoclassical",
                title = "Neoclassical & Minimalist",
                subtitle = "Intimate felt piano, warm cello ostinato & airy studio space",
                category = CAT_CLASSICAL,
                bands = listOf(2.0f, 2.4f, 1.4f, -0.6f, 0.4f, 1.4f, 2.0f, 1.8f, 1.6f, 2.4f),
                preampDb = -1.0f, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                spatialWidth = 1.28f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "neoclassical minimalist max richter olafur arnalds philip glass felt piano"))

            add(register(genrePreset(
                id = "wg_acoustic_harp_guitar",
                title = "Classical Guitar & Harp",
                subtitle = "Delicate nylon string plucks, warm cedar body & shimmering air",
                category = CAT_CLASSICAL,
                bands = listOf(1.0f, 2.0f, 1.4f, -1.0f, 0.6f, 1.8f, 2.4f, 2.2f, 1.8f, 2.4f),
                preampDb = -0.8f, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "classical guitar nylon harp lute fingerstyle acoustic"))

            // =========================================================================
            // 8. LATIN, CARIBBEAN & REGGAE (20 Presets)
            // =========================================================================
            add(register(genrePreset(
                id = "wg_reggaeton",
                title = "Reggaeton & Urbano",
                subtitle = "Heavy dembow kick-bass bounce & upfront Latin vocals",
                category = CAT_LATIN_REGGAE,
                bands = listOf(5.2f, 4.8f, 1.8f, -1.8f, 0.0f, 1.6f, 2.6f, 2.0f, 1.6f, 2.0f),
                preampDb = -1.7f, bassBoost = true, vocalClarity = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                vocalFocus = 0.82f, sepMode = SoundSeparationMode.HIP_HOP_POP, subExciter = 0.66f
            ), "reggaeton urbano dembow bad bunny daddy yankee latin club"))

            add(register(genrePreset(
                id = "wg_salsa",
                title = "Salsa & Timba",
                subtitle = "Fiery brass section, crisp clave/timbales & groovy tumbao bass",
                category = CAT_LATIN_REGGAE,
                bands = listOf(2.6f, 3.6f, 2.0f, -1.2f, 0.6f, 2.0f, 2.8f, 2.4f, 1.8f, 2.0f),
                preampDb = -1.2f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ROCK_LIVE, punch = 0.66f
            ), "salsa timba cuban puerto rico clave brass congas latin dance"))

            add(register(genrePreset(
                id = "wg_bachata",
                title = "Bachata",
                subtitle = "Sparkling requinto guitar, warm bongo slaps & romantic vocals",
                category = CAT_LATIN_REGGAE,
                bands = listOf(2.8f, 3.4f, 1.6f, -1.4f, 0.4f, 1.8f, 2.8f, 2.4f, 1.8f, 2.2f),
                preampDb = -1.2f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                vocalFocus = 0.82f, sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "bachata dominican requinto bongo romeo santos latin"))

            add(register(genrePreset(
                id = "wg_merengue",
                title = "Merengue",
                subtitle = "Driving tambora-güira rhythm, accordion/horns & festive energy",
                category = CAT_LATIN_REGGAE,
                bands = listOf(3.0f, 3.8f, 2.0f, -1.4f, 0.6f, 2.0f, 2.8f, 2.4f, 1.8f, 2.0f),
                preampDb = -1.3f, bassBoost = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ROCK_LIVE
            ), "merengue tambora guira dominican latin dance"))

            add(register(genrePreset(
                id = "wg_cumbia",
                title = "Cumbia & Vallenato",
                subtitle = "Hypnotic bass groove, accordion brilliance & güiro percussion",
                category = CAT_LATIN_REGGAE,
                bands = listOf(3.4f, 4.0f, 2.0f, -1.2f, 0.6f, 1.8f, 2.6f, 2.2f, 1.6f, 1.8f),
                preampDb = -1.3f, bassBoost = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "cumbia vallenato colombian mexican accordion guiro latin"))

            add(register(genrePreset(
                id = "wg_bossa_nova",
                title = "Bossa Nova & MPB",
                subtitle = "Velvety nylon guitar, whispered Brazilian vocals & airy shakers",
                category = CAT_LATIN_REGGAE,
                bands = listOf(1.8f, 2.4f, 1.4f, -1.0f, 0.4f, 1.6f, 2.2f, 1.8f, 1.6f, 2.2f),
                preampDb = -0.9f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                vocalFocus = 0.84f, sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "bossa nova mpb brazil jobim gilberto nylon guitar smooth"))

            add(register(genrePreset(
                id = "wg_samba_pagode",
                title = "Samba & Pagode",
                subtitle = "Deep surdo drum pulse, crisp cavaquinho & Carnival percussion",
                category = CAT_LATIN_REGGAE,
                bands = listOf(3.6f, 4.2f, 2.0f, -1.2f, 0.6f, 1.8f, 2.6f, 2.4f, 1.8f, 2.0f),
                preampDb = -1.4f, bassBoost = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ROCK_LIVE, punch = 0.68f
            ), "samba pagode carnival brazil rio surdo cavaquinho"))

            add(register(genrePreset(
                id = "wg_funk_carioca",
                title = "Brazilian Funk (Baile)",
                subtitle = "Colossal 808 tamborzão bass, vocal chop clarity & club slam",
                category = CAT_LATIN_REGGAE,
                bands = listOf(6.0f, 5.4f, 2.0f, -1.8f, 0.0f, 1.6f, 2.6f, 2.2f, 1.8f, 2.0f),
                preampDb = -1.9f, bassBoost = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                sepMode = SoundSeparationMode.ELECTRONIC_EDM, subExciter = 0.72f
            ), "funk carioca baile funk brazilian funk mandelao tamborzao"))

            add(register(genrePreset(
                id = "wg_tango_argentino",
                title = "Argentine Tango",
                subtitle = "Passionate bandoneon reeds, dramatic violin & warm double bass",
                category = CAT_LATIN_REGGAE,
                bands = listOf(1.8f, 2.6f, 1.6f, -1.0f, 0.8f, 2.0f, 2.6f, 2.0f, 1.4f, 1.8f),
                preampDb = -1.0f,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "tango argentina buenos aires piazzolla bandoneon"))

            add(register(genrePreset(
                id = "wg_mariachi_ranchera",
                title = "Mariachi & Ranchera",
                subtitle = "Guitarrón bass warmth, vibrant trumpets & passionate vocals",
                category = CAT_LATIN_REGGAE,
                bands = listOf(2.4f, 3.2f, 1.8f, -1.2f, 0.8f, 2.2f, 2.8f, 2.2f, 1.6f, 2.0f),
                preampDb = -1.2f, vocalClarity = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "mariachi ranchera banda norteno mexican trumpet guitarron"))

            add(register(genrePreset(
                id = "wg_corridos_tumbados",
                title = "Corridos Tumbados",
                subtitle = "Deep tololoche bass, crisp 12-string requinto & brass punch",
                category = CAT_LATIN_REGGAE,
                bands = listOf(4.2f, 4.0f, 1.8f, -1.4f, 0.4f, 1.8f, 2.8f, 2.2f, 1.6f, 2.0f),
                preampDb = -1.4f, bassBoost = true, vocalClarity = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "corridos tumbados peso pluma natanael regional mexican sierreño"))

            add(register(genrePreset(
                id = "wg_flamenco",
                title = "Flamenco & Spanish Guitar",
                subtitle = "Lightning rasgueado attack, crisp palmas claps & raw cante voice",
                category = CAT_LATIN_REGGAE,
                bands = listOf(1.6f, 2.6f, 1.6f, -1.2f, 0.8f, 2.2f, 3.0f, 2.4f, 1.8f, 2.2f),
                preampDb = -1.0f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.PAHARI_FOLK, punch = 0.68f
            ), "flamenco spanish guitar paco de lucia andalusia palmas cajon"))

            add(register(genrePreset(
                id = "wg_latin_pop",
                title = "Latin Pop & Tropical",
                subtitle = "Sun-drenched acoustic grooves, punchy kick & glossy vocals",
                category = CAT_LATIN_REGGAE,
                bands = listOf(3.6f, 3.6f, 1.4f, -1.4f, 0.2f, 1.8f, 2.6f, 2.2f, 1.6f, 2.2f),
                preampDb = -1.3f, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "latin pop tropical spanish pop shakira karol g"))

            add(register(genrePreset(
                id = "wg_roots_reggae",
                title = "Roots Reggae",
                subtitle = "Heavy warm one-drop bass, crisp off-beat skank & conscious vocals",
                category = CAT_LATIN_REGGAE,
                bands = listOf(4.8f, 4.6f, 2.2f, -1.2f, 0.4f, 1.6f, 2.4f, 1.8f, 1.2f, 1.6f),
                preampDb = -1.5f, bassBoost = true, vocalClarity = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "reggae roots reggae bob marley jamaica rastafari one drop"))

            add(register(genrePreset(
                id = "wg_dub_reggae",
                title = "Dub Reggae & Sound System",
                subtitle = "Earth-shaking sub-bass, spring reverb echoes & tape delay trails",
                category = CAT_LATIN_REGGAE,
                bands = listOf(5.8f, 5.2f, 2.2f, -1.4f, 0.0f, 1.2f, 2.0f, 1.8f, 1.6f, 2.2f),
                preampDb = -1.8f, bassBoost = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.MICRO_HAAS_360,
                spatialWidth = 1.34f, spatialRoomSize = 0.36f, sepMode = SoundSeparationMode.ELECTRONIC_EDM,
                subExciter = 0.70f
            ), "dub reggae king tubby lee perry sound system sub bass"))

            add(register(genrePreset(
                id = "wg_dancehall",
                title = "Dancehall & Bashment",
                subtitle = "Punchy riddim bass, razor patois vocal delivery & party drive",
                category = CAT_LATIN_REGGAE,
                bands = listOf(5.2f, 4.8f, 1.8f, -1.6f, 0.2f, 1.8f, 2.8f, 2.2f, 1.6f, 1.8f),
                preampDb = -1.7f, bassBoost = true, vocalClarity = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "dancehall bashment jamaica riddim sean paul vybz kartel"))

            add(register(genrePreset(
                id = "wg_ska_rocksteady",
                title = "Ska & Rocksteady",
                subtitle = "Upbeat horn riffs, snappy upstroke guitar & bouncy bassline",
                category = CAT_LATIN_REGGAE,
                bands = listOf(2.8f, 3.6f, 2.0f, -1.2f, 0.6f, 2.0f, 2.8f, 2.2f, 1.6f, 1.8f),
                preampDb = -1.2f,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ROCK_LIVE
            ), "ska rocksteady two tone brass horn upbeat"))

            add(register(genrePreset(
                id = "wg_calypso_soca",
                title = "Soca & Calypso",
                subtitle = "Sparkling steelpan harmonics, Carnival bass & energetic vocals",
                category = CAT_LATIN_REGGAE,
                bands = listOf(4.2f, 4.2f, 1.8f, -1.4f, 0.4f, 1.8f, 2.8f, 2.6f, 2.0f, 2.4f),
                preampDb = -1.5f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ELECTRONIC_EDM
            ), "soca calypso steelpan caribbean trinidad carnival"))

            add(register(genrePreset(
                id = "wg_bolero_trova",
                title = "Bolero & Nueva Trova",
                subtitle = "Warm acoustic trio guitars, velvety vocals & nostalgic glow",
                category = CAT_LATIN_REGGAE,
                bands = listOf(1.4f, 2.2f, 1.4f, -1.0f, 0.8f, 2.2f, 2.6f, 1.6f, 1.2f, 1.8f),
                preampDb = -0.9f, vocalClarity = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                vocalFocus = 0.86f, sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "bolero trova cuban romantic acoustic latin ballad"))

            add(register(genrePreset(
                id = "wg_zouk_kompa",
                title = "Zouk & Kompa",
                subtitle = "Silky Caribbean synth-bass, crisp guitar hooks & smooth groove",
                category = CAT_LATIN_REGGAE,
                bands = listOf(4.0f, 4.0f, 1.8f, -1.4f, 0.2f, 1.6f, 2.4f, 2.2f, 1.8f, 2.2f),
                preampDb = -1.4f, bassBoost = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "zouk kompa kizomba haiti martinique caribbean"))

            // =========================================================================
            // 9. AFRICAN & MIDDLE EASTERN (16 Presets)
            // =========================================================================
            add(register(genrePreset(
                id = "wg_afrobeats",
                title = "Afrobeats",
                subtitle = "Infectious shaker groove, warm round bass & smooth West African vocals",
                category = CAT_AFRICAN_ME,
                bands = listOf(4.6f, 4.4f, 1.8f, -1.6f, 0.2f, 1.6f, 2.6f, 2.2f, 1.8f, 2.2f),
                preampDb = -1.5f, bassBoost = true, vocalClarity = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                vocalFocus = 0.80f, sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "afrobeats nigeria ghana burna boy wizkid davido rema afropop"))

            add(register(genrePreset(
                id = "wg_amapiano",
                title = "Amapiano",
                subtitle = "Deep resonant South African log-drum bass, airy pads & shakers",
                category = CAT_AFRICAN_ME,
                bands = listOf(5.4f, 4.8f, 2.0f, -1.6f, -0.2f, 1.2f, 2.2f, 2.2f, 2.0f, 2.4f),
                preampDb = -1.7f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                spatialWidth = 1.28f, sepMode = SoundSeparationMode.ELECTRONIC_EDM, subExciter = 0.68f
            ), "amapiano south africa log drum piano house yanos"))

            add(register(genrePreset(
                id = "wg_afrobeat_classic",
                title = "Classic Afrobeat & Highlife",
                subtitle = "Polyrhythmic percussion, brass horn fire & funky guitar interlock",
                category = CAT_AFRICAN_ME,
                bands = listOf(3.0f, 3.8f, 2.0f, -1.2f, 0.6f, 1.8f, 2.6f, 2.2f, 1.6f, 1.8f),
                preampDb = -1.3f,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ROCK_LIVE
            ), "afrobeat fela kuti highlife ghana nigeria polyrhythm brass"))

            add(register(genrePreset(
                id = "wg_soukous_rumba",
                title = "Soukous & Congolese Rumba",
                subtitle = "Sparkling sebene lead guitars, danceable bass & warm vocals",
                category = CAT_AFRICAN_ME,
                bands = listOf(2.8f, 3.4f, 1.6f, -1.4f, 0.4f, 2.0f, 2.8f, 2.4f, 1.8f, 2.2f),
                preampDb = -1.2f, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "soukous congolese rumba ndombolo africa sebene guitar"))

            add(register(genrePreset(
                id = "wg_gqom_kuduro",
                title = "Gqom, Kuduro & Afro-House",
                subtitle = "Hypnotic dark tribal drums, heavy sub hits & wide club space",
                category = CAT_AFRICAN_ME,
                bands = listOf(5.2f, 4.8f, 2.0f, -1.8f, -0.2f, 1.4f, 2.4f, 2.4f, 2.0f, 2.2f),
                preampDb = -1.7f, bassBoost = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                sepMode = SoundSeparationMode.ELECTRONIC_EDM
            ), "gqom kuduro afro house black coffee angola durban tribal"))

            add(register(genrePreset(
                id = "wg_ethio_jazz",
                title = "Ethio-Jazz",
                subtitle = "Hypnotic pentatonic organ, warm brass & vintage Addis Ababa groove",
                category = CAT_AFRICAN_ME,
                bands = listOf(2.4f, 3.2f, 1.8f, -0.8f, 0.8f, 1.8f, 2.4f, 1.8f, 1.4f, 1.8f),
                preampDb = -1.1f,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.ROCK_LIVE
            ), "ethio jazz ethiopian mulatu astatke addis ababa brass"))

            add(register(genrePreset(
                id = "wg_desert_blues",
                title = "Desert Blues & Tuareg",
                subtitle = "Hypnotic Saharan guitars, handclaps & warm dry acoustic tone",
                category = CAT_AFRICAN_ME,
                bands = listOf(2.0f, 3.0f, 1.8f, -1.0f, 0.8f, 2.0f, 2.6f, 2.0f, 1.4f, 1.8f),
                preampDb = -1.0f,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.ROCK_LIVE
            ), "desert blues tuareg tinariwen mali sahara guitar"))

            add(register(genrePreset(
                id = "wg_gnawa_chaabi",
                title = "Gnawa & Moroccan Chaabi",
                subtitle = "Deep guembri bass lute, metallic qraqeb castanets & trance rhythm",
                category = CAT_AFRICAN_ME,
                bands = listOf(3.8f, 4.2f, 2.0f, -1.2f, 0.4f, 1.8f, 2.6f, 2.4f, 1.8f, 2.0f),
                preampDb = -1.4f, bassBoost = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "gnawa chaabi morocco maghreb guembri qraqeb trance"))

            add(register(genrePreset(
                id = "wg_rai_north_africa",
                title = "Raï & Maghreb Pop",
                subtitle = "Driving darbuka beat, expressive synth leads & passionate vocals",
                category = CAT_AFRICAN_ME,
                bands = listOf(3.6f, 4.0f, 1.8f, -1.4f, 0.4f, 1.8f, 2.8f, 2.2f, 1.6f, 2.0f),
                preampDb = -1.4f, bassBoost = true, vocalClarity = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "rai algeria khaled maghreb north african darbuka"))

            add(register(genrePreset(
                id = "wg_arabic_classical",
                title = "Arabic Classical & Oud",
                subtitle = "Warm resonant oud, sparkling qanun zither & rich maqam strings",
                category = CAT_AFRICAN_ME,
                bands = listOf(1.6f, 2.4f, 1.4f, -1.0f, 0.6f, 2.0f, 2.6f, 2.2f, 1.8f, 2.2f),
                preampDb = -1.0f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                vocalFocus = 0.84f, sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "arabic classical oud qanun ney maqam umm kulthum fairuz tarab"))

            add(register(genrePreset(
                id = "wg_arabic_pop",
                title = "Arabic Pop & Khaliji",
                subtitle = "Crisp tabla-darbuka snap, glossy strings & commanding vocals",
                category = CAT_AFRICAN_ME,
                bands = listOf(3.8f, 4.0f, 1.6f, -1.6f, 0.2f, 1.8f, 2.8f, 2.2f, 1.6f, 2.2f),
                preampDb = -1.4f, bassBoost = true, vocalClarity = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "arabic pop khaliji egyptian lebanese amr diab habibi"))

            add(register(genrePreset(
                id = "wg_dabke_levant",
                title = "Dabke & Levantine Folk",
                subtitle = "Festive mijwiz reed brilliance, stomping tabl drum & high energy",
                category = CAT_AFRICAN_ME,
                bands = listOf(3.8f, 4.4f, 2.0f, -1.4f, 0.4f, 1.8f, 2.6f, 2.4f, 1.8f, 2.0f),
                preampDb = -1.4f, bassBoost = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "dabke levant syria lebanon palestine jordan mijwiz wedding"))

            add(register(genrePreset(
                id = "wg_turkish_anatolian",
                title = "Turkish & Anatolian Rock",
                subtitle = "Electric bağlama saz bite, warm vintage drums & rich vocals",
                category = CAT_AFRICAN_ME,
                bands = listOf(2.8f, 3.4f, 1.8f, -1.2f, 0.6f, 2.0f, 2.6f, 2.2f, 1.6f, 2.0f),
                preampDb = -1.2f, vocalClarity = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.ROCK_LIVE
            ), "turkish anatolian rock baglama saz arabesk altin gun istanbul"))

            add(register(genrePreset(
                id = "wg_persian_traditional",
                title = "Persian & Iranian Classical",
                subtitle = "Delicate santur & tar plucks, warm tombak drum & soulful vocals",
                category = CAT_AFRICAN_ME,
                bands = listOf(1.4f, 2.2f, 1.2f, -1.0f, 0.6f, 1.8f, 2.6f, 2.2f, 1.8f, 2.4f),
                preampDb = -0.9f, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "persian iranian santur tar setar tombak kamancheh classical"))

            add(register(genrePreset(
                id = "wg_bongo_taarab",
                title = "East African Bongo & Taarab",
                subtitle = "Swahili percussion bounce, oud-violin blend & clear vocals",
                category = CAT_AFRICAN_ME,
                bands = listOf(3.8f, 3.8f, 1.6f, -1.4f, 0.4f, 1.8f, 2.6f, 2.0f, 1.6f, 2.0f),
                preampDb = -1.4f, bassBoost = true, vocalClarity = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "bongo flava taarab swahili kenya tanzania east africa"))

            add(register(genrePreset(
                id = "wg_african_drumming",
                title = "West African Djembe & Kora",
                subtitle = "Crisp djembe slaps, deep dundun bass & sparkling 21-string kora",
                category = CAT_AFRICAN_ME,
                bands = listOf(3.4f, 4.2f, 2.0f, -1.2f, 0.6f, 1.8f, 2.8f, 2.4f, 2.0f, 2.4f),
                preampDb = -1.3f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.PAHARI_FOLK, punch = 0.70f
            ), "djembe kora balafon mbira talking drum african percussion"))

            // =========================================================================
            // 10. WORLD, COUNTRY & TRADITIONAL (20 Presets)
            // =========================================================================
            add(register(genrePreset(
                id = "wg_celtic_irish",
                title = "Celtic & Irish Folk",
                subtitle = "Lively fiddle, airy tin whistle, bodhrán thump & warm harp",
                category = CAT_WORLD_TRAD,
                bands = listOf(2.0f, 2.8f, 1.4f, -1.2f, 0.6f, 2.0f, 2.8f, 2.4f, 1.8f, 2.4f),
                preampDb = -1.1f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "celtic irish scottish fiddle tin whistle bodhran harp jig reel"))

            add(register(genrePreset(
                id = "wg_scottish_bagpipes",
                title = "Highland Bagpipes & Drums",
                subtitle = "Controlled chanter brilliance, rich drone body & crisp snare corps",
                category = CAT_WORLD_TRAD,
                bands = listOf(2.4f, 3.2f, 1.8f, -1.0f, 0.6f, 1.6f, 2.0f, 1.2f, 1.0f, 1.6f),
                preampDb = -1.2f,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                spatialWidth = 1.30f, sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "scottish bagpipes highland pipe band drums"))

            add(register(genrePreset(
                id = "wg_country_classic",
                title = "Classic Country & Outlaw",
                subtitle = "Warm pedal steel, crisp acoustic strums & storytelling vocals",
                category = CAT_WORLD_TRAD,
                bands = listOf(2.0f, 2.8f, 1.6f, -1.2f, 0.8f, 2.2f, 2.8f, 1.8f, 1.2f, 1.6f),
                preampDb = -1.0f, vocalClarity = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                vocalFocus = 0.86f, sepMode = SoundSeparationMode.ROCK_LIVE
            ), "country classic country outlaw cash willie nashville pedal steel"))

            add(register(genrePreset(
                id = "wg_country_modern",
                title = "Modern Country & Americana",
                subtitle = "Punchy Nashville drums, glossy acoustic guitars & upfront voice",
                category = CAT_WORLD_TRAD,
                bands = listOf(3.0f, 3.4f, 1.4f, -1.4f, 0.4f, 1.8f, 2.6f, 2.0f, 1.4f, 2.0f),
                preampDb = -1.2f, bassBoost = true, vocalClarity = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "modern country americana nashville bro country pop country"))

            add(register(genrePreset(
                id = "wg_bluegrass",
                title = "Bluegrass & Appalachian",
                subtitle = "Razor banjo rolls, crisp mandolin chop & woody upright bass",
                category = CAT_WORLD_TRAD,
                bands = listOf(1.6f, 2.6f, 1.4f, -1.4f, 0.8f, 2.0f, 3.0f, 2.4f, 1.8f, 2.2f),
                preampDb = -1.0f, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.PAHARI_FOLK, punch = 0.66f
            ), "bluegrass banjo mandolin fiddle appalachian acoustic folk"))

            add(register(genrePreset(
                id = "wg_nordic_viking",
                title = "Nordic & Viking Folk",
                subtitle = "Deep frame drums, resonant tagelharpa & haunting fjord reverb",
                category = CAT_WORLD_TRAD,
                bands = listOf(4.0f, 3.8f, 1.8f, -1.0f, 0.4f, 1.6f, 2.2f, 1.8f, 1.6f, 2.4f),
                preampDb = -1.4f, bassBoost = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.MICRO_HAAS_360,
                spatialWidth = 1.36f, spatialRoomSize = 0.38f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "nordic viking folk wardruna heilung scandinavian norse shamanic"))

            add(register(genrePreset(
                id = "wg_balkan_klezmer",
                title = "Balkan Brass & Klezmer",
                subtitle = "Jubilant trumpet/clarinet fire, tuba bass & rapid accordion",
                category = CAT_WORLD_TRAD,
                bands = listOf(2.8f, 3.6f, 1.8f, -1.2f, 0.6f, 2.0f, 2.8f, 2.4f, 1.8f, 2.0f),
                preampDb = -1.2f,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ROCK_LIVE
            ), "balkan brass klezmer gypsy brass accordion clarinet tuba"))

            add(register(genrePreset(
                id = "wg_greek_rembetiko",
                title = "Greek Rembetiko & Bouzouki",
                subtitle = "Crystalline bouzouki plucks, warm guitar & soulful Mediterranean tone",
                category = CAT_WORLD_TRAD,
                bands = listOf(1.6f, 2.4f, 1.4f, -1.2f, 0.6f, 2.0f, 2.8f, 2.4f, 1.8f, 2.2f),
                preampDb = -1.0f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "greek rembetiko bouzouki laiko mediterranean folk"))

            add(register(genrePreset(
                id = "wg_japanese_trad",
                title = "Japanese Koto, Taiko & Shakuhachi",
                subtitle = "Thunderous taiko sub-boom, airy bamboo flute & koto sparkle",
                category = CAT_WORLD_TRAD,
                bands = listOf(4.2f, 3.6f, 1.4f, -1.2f, 0.4f, 1.6f, 2.6f, 2.4f, 2.0f, 2.6f),
                preampDb = -1.4f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                spatialWidth = 1.32f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "japanese koto taiko shamisen shakuhachi gagaku enka zen"))

            add(register(genrePreset(
                id = "wg_chinese_trad",
                title = "Chinese Guqin, Erhu & Guzheng",
                subtitle = "Silky erhu bow expression, cascading guzheng & serene hall space",
                category = CAT_WORLD_TRAD,
                bands = listOf(1.4f, 2.0f, 1.2f, -1.0f, 0.6f, 1.8f, 2.6f, 2.2f, 2.0f, 2.6f),
                preampDb = -0.9f, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                spatialWidth = 1.28f, sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "chinese guqin guzheng erhu pipa dizi traditional silk bamboo"))

            add(register(genrePreset(
                id = "wg_gamelan_sea",
                title = "Indonesian Gamelan & SE Asian",
                subtitle = "Shimmering bronze metallophones, deep gong bloom & smooth highs",
                category = CAT_WORLD_TRAD,
                bands = listOf(3.2f, 3.0f, 1.4f, -1.2f, 0.2f, 1.4f, 2.2f, 2.0f, 1.8f, 2.4f),
                preampDb = -1.2f, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.MICRO_HAAS_360,
                spatialWidth = 1.36f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "gamelan bali java indonesia dangdut thai vietnamese southeast asia gong"))

            add(register(genrePreset(
                id = "wg_hawaiian_polynesian",
                title = "Hawaiian & Polynesian Island",
                subtitle = "Warm slack-key guitar, sparkling ukulele & gentle ocean breeze",
                category = CAT_WORLD_TRAD,
                bands = listOf(1.8f, 2.4f, 1.4f, -1.0f, 0.6f, 1.8f, 2.6f, 2.0f, 1.6f, 2.2f),
                preampDb = -0.9f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "hawaiian ukulele slack key polynesian island pacific"))

            add(register(genrePreset(
                id = "wg_andean_panflute",
                title = "Andean Pan Flute & Charango",
                subtitle = "Breathy zampona flutes, bright charango strings & bombo drum",
                category = CAT_WORLD_TRAD,
                bands = listOf(2.4f, 3.0f, 1.4f, -1.2f, 0.6f, 1.8f, 2.6f, 2.4f, 2.0f, 2.6f),
                preampDb = -1.1f, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                spatialWidth = 1.30f, sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "andean pan flute peru bolivia charango quena bombo"))

            add(register(genrePreset(
                id = "wg_native_american",
                title = "Native American Flute & Drum",
                subtitle = "Heartbeat powwow drum, warm cedar flute breath & open sky",
                category = CAT_WORLD_TRAD,
                bands = listOf(3.4f, 3.4f, 1.6f, -1.0f, 0.4f, 1.6f, 2.4f, 1.8f, 1.6f, 2.4f),
                preampDb = -1.2f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.MICRO_HAAS_360,
                spatialWidth = 1.34f, sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "native american indigenous cedar flute powwow drum"))

            add(register(genrePreset(
                id = "wg_australian_didgeridoo",
                title = "Didgeridoo & Aboriginal",
                subtitle = "Deep sub-fundamental drone resonance & crisp clapstick rhythm",
                category = CAT_WORLD_TRAD,
                bands = listOf(5.0f, 4.4f, 2.2f, -0.8f, 0.4f, 1.4f, 2.2f, 1.8f, 1.4f, 1.8f),
                preampDb = -1.6f, bassBoost = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "didgeridoo aboriginal australian drone clapstick"))

            add(register(genrePreset(
                id = "wg_slavic_balalaika",
                title = "Slavic & Russian Folk",
                subtitle = "Bright balalaika tremolos, rich bayan accordion & deep bass choir",
                category = CAT_WORLD_TRAD,
                bands = listOf(2.4f, 3.0f, 1.6f, -1.0f, 0.6f, 1.8f, 2.6f, 2.2f, 1.6f, 2.0f),
                preampDb = -1.1f, vocalClarity = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "russian slavic ukrainian polish balalaika bayan kalinka folk"))

            add(register(genrePreset(
                id = "wg_fado_portuguese",
                title = "Portuguese Fado",
                subtitle = "Shimmering 12-string guitarra portuguesa & deeply soulful voice",
                category = CAT_WORLD_TRAD,
                bands = listOf(1.2f, 2.0f, 1.2f, -1.2f, 0.6f, 2.2f, 2.8f, 2.2f, 1.6f, 2.2f),
                preampDb = -0.9f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                vocalFocus = 0.88f, sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "fado portuguese lisbon guitarra acoustic vocal"))

            add(register(genrePreset(
                id = "wg_alpine_polka",
                title = "Alpine, Polka & Oktoberfest",
                subtitle = "Oompah tuba punch, lively accordion & bright festive brass",
                category = CAT_WORLD_TRAD,
                bands = listOf(2.8f, 3.6f, 1.8f, -1.0f, 0.6f, 1.8f, 2.6f, 2.0f, 1.6f, 1.8f),
                preampDb = -1.2f,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                sepMode = SoundSeparationMode.ROCK_LIVE
            ), "polka alpine german austrian swiss accordion tuba oktoberfest"))

            add(register(genrePreset(
                id = "wg_mongolian_throat",
                title = "Mongolian Throat & Morin Khuur",
                subtitle = "Deep khoomei overtone clarity, horsehead fiddle & vast steppe",
                category = CAT_WORLD_TRAD,
                bands = listOf(3.8f, 3.6f, 1.8f, -0.8f, 0.6f, 1.8f, 2.6f, 2.2f, 1.8f, 2.4f),
                preampDb = -1.3f, bassBoost = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.MICRO_HAAS_360,
                spatialWidth = 1.36f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "mongolian throat singing khoomei hu morin khuur steppe central asia"))

            add(register(genrePreset(
                id = "wg_korean_gugak",
                title = "Korean Gugak & Gayageum",
                subtitle = "Silky gayageum zither plucks, janggu drum & expressive pansori",
                category = CAT_WORLD_TRAD,
                bands = listOf(2.0f, 2.8f, 1.4f, -1.0f, 0.6f, 2.0f, 2.6f, 2.2f, 1.8f, 2.4f),
                preampDb = -1.0f, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                sepMode = SoundSeparationMode.PAHARI_FOLK
            ), "korean gugak gayageum pansori janggu traditional"))

            // =========================================================================
            // 11. CINEMA, GAMING, SPOKEN WORD & UTILITY (20 Presets)
            // =========================================================================
            add(register(genrePreset(
                id = "wg_imax_action_movie",
                title = "IMAX Action Movie",
                subtitle = "Seismic LFE explosions, crystal center dialogue & 360° surround SFX",
                category = CAT_CINEMA_UTILITY,
                bands = listOf(5.0f, 4.4f, 1.6f, -2.2f, 0.4f, 2.0f, 3.2f, 2.4f, 1.6f, 2.4f),
                preampDb = -1.7f, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CINEMA_SURROUND, betaDsp = BetaDspMode.MICRO_HAAS_360,
                spatialWidth = 1.38f, spatialDepth = 0.62f, spatialRoomSize = 0.34f,
                vocalFocus = 0.84f, sepMode = SoundSeparationMode.CINEMA_SPATIAL, subExciter = 0.66f
            ), "imax action movie netflix prime film blockbuster explosion dialogue"))

            add(register(genrePreset(
                id = "wg_scifi_thriller",
                title = "Sci-Fi & Thriller Cinema",
                subtitle = "Sub-harmonic tension, hyper-detailed foley & wide atmospheric dome",
                category = CAT_CINEMA_UTILITY,
                bands = listOf(4.6f, 3.8f, 1.2f, -2.0f, 0.2f, 1.8f, 3.0f, 2.6f, 2.2f, 2.8f),
                preampDb = -1.6f, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CINEMA_SURROUND, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                spatialWidth = 1.40f, spatialDepth = 0.62f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "sci-fi scifi thriller horror suspense movie space dune interstellar"))

            add(register(genrePreset(
                id = "wg_comedy_sitcom",
                title = "TV Drama & Comedy",
                subtitle = "Natural living-room dialogue clarity with zero muddy room boom",
                category = CAT_CINEMA_UTILITY,
                bands = listOf(-1.5f, -0.5f, 0.2f, -2.2f, 0.8f, 2.4f, 3.2f, 1.8f, 0.8f, 1.0f),
                preampDb = -1.0f, vocalClarity = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                vocalFocus = 0.90f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "tv show drama comedy sitcom series netflix hotstar dialogue"))

            add(register(genrePreset(
                id = "wg_sports_stadium",
                title = "Live Sports & Stadium",
                subtitle = "Clear commentator voice above roaring crowd & stadium impact",
                category = CAT_CINEMA_UTILITY,
                bands = listOf(2.4f, 2.6f, 1.0f, -1.8f, 0.6f, 2.4f, 3.2f, 2.2f, 1.4f, 1.8f),
                preampDb = -1.2f, vocalClarity = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                spatialWidth = 1.32f, vocalFocus = 0.86f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "sports cricket football ipl fifa stadium live broadcast commentary"))

            add(register(genrePreset(
                id = "wg_podcast_studio",
                title = "Podcast & Talk Radio",
                subtitle = "Broadcast-mic voice presence, de-boomed chest & zero sibilance",
                category = CAT_CINEMA_UTILITY,
                bands = listOf(-4.5f, -2.5f, -0.8f, -3.0f, 0.8f, 2.8f, 3.8f, 2.0f, 0.4f, 0.4f),
                preampDb = -1.1f, vocalClarity = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                spatialWidth = 1.04f, msWidth = 1.02f, vocalFocus = 0.92f,
                sepMode = SoundSeparationMode.CINEMA_SPATIAL, subExciter = 0.22f
            ), "podcast talk radio interview youtube commentary voice speech"))

            add(register(genrePreset(
                id = "wg_audiobook_warm",
                title = "Audiobook & Narration",
                subtitle = "Fatigue-free warm storyteller voice for multi-hour listening",
                category = CAT_CINEMA_UTILITY,
                bands = listOf(-3.5f, -1.5f, 0.2f, -2.0f, 0.8f, 2.4f, 3.0f, 1.4f, 0.0f, 0.2f),
                preampDb = -0.9f, vocalClarity = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                spatialWidth = 1.04f, vocalFocus = 0.92f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "audiobook audible narration story reading lecture study"))

            add(register(genrePreset(
                id = "wg_asmr_whisper",
                title = "ASMR & Binaural Whisper",
                subtitle = "Ultra-detailed close-mic tingles, 3D ear-to-ear spatial & silky air",
                category = CAT_CINEMA_UTILITY,
                bands = listOf(-1.0f, 0.0f, 0.4f, -1.4f, 0.6f, 2.0f, 3.2f, 2.8f, 2.6f, 3.2f),
                preampDb = -1.0f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.LATE_NIGHT_LOUDNESS, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                spatialWidth = 1.38f, vocalFocus = 0.68f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "asmr whisper binaural tingles tapping sleep relax"))

            add(register(genrePreset(
                id = "wg_gaming_open_world",
                title = "Open-World RPG Gaming",
                subtitle = "Epic environmental ambience, cinematic explosions & crisp NPC voice",
                category = CAT_CINEMA_UTILITY,
                bands = listOf(4.2f, 3.8f, 1.4f, -1.8f, 0.4f, 2.0f, 3.0f, 2.4f, 2.0f, 2.6f),
                preampDb = -1.5f, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CINEMA_SURROUND, betaDsp = BetaDspMode.BINAURAL_HRTF_3D,
                spatialWidth = 1.38f, spatialDepth = 0.60f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "rpg gaming open world adventure ps5 xbox pc gta witcher zelda"))

            add(register(genrePreset(
                id = "wg_gaming_battle_royale",
                title = "Battle Royale & BGMI/PUBG",
                subtitle = "Pinpoint footsteps, reload clicks & gunfire direction without ear fatigue",
                category = CAT_CINEMA_UTILITY,
                bands = listOf(-4.5f, -2.0f, 1.2f, -2.4f, 1.4f, 2.8f, 4.0f, 3.2f, 2.0f, 1.4f),
                preampDb = -1.3f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                spatialWidth = 1.36f, sepMode = SoundSeparationMode.CINEMA_SPATIAL, punch = 0.74f
            ), "bgmi pubg codm free fire valorant apex battle royale footsteps gaming"))

            add(register(genrePreset(
                id = "wg_gaming_racing",
                title = "Racing & Motorsport Sim",
                subtitle = "Roaring V10/V8 exhaust growl, tire screech detail & cockpit depth",
                category = CAT_CINEMA_UTILITY,
                bands = listOf(4.6f, 4.8f, 2.4f, -1.2f, 0.6f, 1.8f, 2.6f, 2.4f, 1.8f, 2.0f),
                preampDb = -1.6f, bassBoost = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                spatialWidth = 1.30f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "racing forza gran turismo f1 motorsport engine car gaming"))

            add(register(genrePreset(
                id = "wg_sleep_rain_noise",
                title = "Sleep, Rain & Brown Noise",
                subtitle = "Soothing rolled-off highs, warm pink/brown blanket & zero harshness",
                category = CAT_CINEMA_UTILITY,
                bands = listOf(2.6f, 2.4f, 1.6f, 0.8f, 0.2f, -0.4f, -1.2f, -2.0f, -2.6f, -3.0f),
                preampDb = -0.8f,
                masterDsp = MasterDspMode.LATE_NIGHT_LOUDNESS, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                spatialWidth = 1.26f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "sleep rain thunder white noise brown noise pink noise ocean calm"))

            add(register(genrePreset(
                id = "wg_meditation_yoga",
                title = "Meditation, Yoga & Singing Bowls",
                subtitle = "Pure Tibetan bowl overtones, peaceful 360° calm & gentle warmth",
                category = CAT_CINEMA_UTILITY,
                bands = listOf(1.8f, 2.0f, 1.2f, -0.4f, 0.2f, 1.2f, 1.8f, 1.8f, 2.0f, 2.6f),
                preampDb = -0.9f, trebleAir = true,
                masterDsp = MasterDspMode.CONCERT_HALL_3D, betaDsp = BetaDspMode.MICRO_HAAS_360,
                spatialWidth = 1.38f, spatialRoomSize = 0.38f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "meditation yoga singing bowl chakra om zen mindfulness heal 432hz"))

            add(register(genrePreset(
                id = "wg_study_deep_focus",
                title = "Study & Deep Focus",
                subtitle = "Balanced non-distracting warmth & smooth treble for concentration",
                category = CAT_CINEMA_UTILITY,
                bands = listOf(1.2f, 1.6f, 1.0f, -0.6f, 0.4f, 1.0f, 1.4f, 0.8f, 0.4f, 0.8f),
                preampDb = -0.8f,
                masterDsp = MasterDspMode.LATE_NIGHT_LOUDNESS, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "study deep focus work productivity concentration reading"))

            add(register(genrePreset(
                id = "wg_workout_hiit",
                title = "Workout & Gym HIIT Pump",
                subtitle = "Adrenaline sub-bass slam, crisp beat drive & high-energy punch",
                category = CAT_CINEMA_UTILITY,
                bands = listOf(5.6f, 5.2f, 2.2f, -1.6f, 0.0f, 1.6f, 2.6f, 2.4f, 2.0f, 2.4f),
                preampDb = -1.8f, bassBoost = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                sepMode = SoundSeparationMode.ELECTRONIC_EDM, subExciter = 0.68f, punch = 0.74f
            ), "workout gym hiit running fitness cardio pump motivation"))

            add(register(genrePreset(
                id = "wg_car_audio_cabin",
                title = "Car Audio Cabin",
                subtitle = "Road-noise sub compensation, door-speaker mud cut & dash clarity",
                category = CAT_CINEMA_UTILITY,
                bands = listOf(4.2f, 3.6f, 0.6f, -2.4f, 0.2f, 1.8f, 2.8f, 2.2f, 1.6f, 2.0f),
                preampDb = -1.4f, bassBoost = true, vocalClarity = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.ADAPTIVE_TRANSIENT_PUNCH,
                spatialMode = SpatialRenderMode.CROSSTALK_CANCEL, sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "car audio driving road trip bluetooth car stereo cabin"))

            add(register(genrePreset(
                id = "wg_outdoor_party",
                title = "Outdoor & Party Speaker",
                subtitle = "Open-air bass projection, vocal cut-through & zero clipping",
                category = CAT_CINEMA_UTILITY,
                bands = listOf(4.0f, 5.2f, 3.0f, -1.2f, 0.4f, 2.0f, 3.0f, 2.4f, 2.0f, 2.2f),
                preampDb = -1.6f, bassBoost = true, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.CLUB_PUNCH, betaDsp = BetaDspMode.DYNAMIC_PHASE_BASS,
                spatialMode = SpatialRenderMode.CROSSTALK_CANCEL, sepMode = SoundSeparationMode.ELECTRONIC_EDM
            ), "party outdoor speaker jbl portable picnic louder"))

            add(register(genrePreset(
                id = "wg_hearing_clarity",
                title = "Hearing Clarity & Voice Boost",
                subtitle = "Consonant-band lift (2–6 kHz) & low-frequency rumble reduction",
                category = CAT_CINEMA_UTILITY,
                bands = listOf(-4.0f, -2.5f, -1.0f, -2.0f, 0.8f, 2.6f, 4.2f, 4.0f, 2.6f, 1.4f),
                preampDb = -1.2f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                vocalFocus = 0.92f, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "hearing clarity voice boost seniors speech intelligibility clear"))

            add(register(genrePreset(
                id = "wg_vinyl_turntable",
                title = "Vinyl Turntable Warmth",
                subtitle = "Rich RIAA-inspired analog body, smooth mids & silky rolled top",
                category = CAT_CINEMA_UTILITY,
                bands = listOf(2.4f, 3.0f, 2.0f, 0.4f, 0.4f, 1.2f, 1.6f, 0.8f, 0.2f, 0.8f),
                preampDb = -1.0f,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.ROCK_LIVE
            ), "vinyl turntable analog record tube warm audiophile"))

            add(register(genrePreset(
                id = "wg_cassette_tape",
                title = "Retro Cassette Tape",
                subtitle = "Nostalgic 80s/90s Walkman warmth, saturated mids & soft highs",
                category = CAT_CINEMA_UTILITY,
                bands = listOf(2.0f, 3.2f, 2.4f, 0.8f, 0.6f, 1.4f, 1.2f, -0.4f, -1.4f, -2.0f),
                preampDb = -1.0f,
                masterDsp = MasterDspMode.STUDIO_GLUE, betaDsp = BetaDspMode.ANALOG_TUBE_WARMTH,
                sepMode = SoundSeparationMode.HIP_HOP_POP
            ), "cassette tape walkman retro vintage 80s 90s analog"))

            add(register(genrePreset(
                id = "wg_small_phone_clarity",
                title = "Tiny Phone Speaker Unmask",
                subtitle = "Sub-120Hz excursion guard, tight 180Hz punch & crisp stereo XTC",
                category = CAT_CINEMA_UTILITY,
                bands = listOf(-4.0f, -1.0f, 2.6f, -2.6f, 0.6f, 2.2f, 3.2f, 2.6f, 1.8f, 2.0f),
                preampDb = -1.1f, vocalClarity = true, trebleAir = true,
                masterDsp = MasterDspMode.VOCAL_CLARITY, betaDsp = BetaDspMode.VOCAL_AIR_EXCITER,
                spatialMode = SpatialRenderMode.CROSSTALK_CANCEL, sepMode = SoundSeparationMode.CINEMA_SPATIAL
            ), "phone speaker mobile speaker tiny speaker clear loud unmask xtc"))
        }
    }
}
