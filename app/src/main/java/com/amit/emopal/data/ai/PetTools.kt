package com.amit.emopal.data.ai

import com.amit.emopal.domain.billing.PlanLimits
import com.amit.emopal.domain.command.PetCommand
import com.amit.emopal.domain.model.DrivePersona
import com.amit.emopal.domain.model.Emotion
import com.amit.emopal.domain.model.MemoryCategory
import com.amit.emopal.domain.model.GameKind
import com.amit.emopal.domain.model.LocalStart
import com.amit.emopal.domain.model.RoundWinner
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull

/**
 * The model's entire surface area on this phone, declared once.
 *
 * [parse] is the trust boundary: whatever the model emits gets turned into a
 * [PetCommand] or into null. There is no `else -> reflectivelyCall(name)` escape hatch, so a
 * hallucinated tool name cannot become an action the app never implemented. Calls and message
 * replies go one step further: [callContact] and [replyToMessage] only queue, and nothing leaves
 * the phone until a separate [confirmPhoneAction] — see
 * [com.amit.emopal.domain.service.PendingPhoneAction].
 */
object PetTools {

    private val playMusic = FunctionDeclaration(
        name = "playMusic",
        description = "Play music or a song. Use for any request to hear music.",
        parameters = mapOf(
            "query" to Schema.string("Song, artist, album or mood to play, e.g. 'Arijit Singh sad songs'")
        )
    )

    private val playVideo = FunctionDeclaration(
        name = "playVideo",
        description = "Play a video from YouTube. Parked, it plays right here on screen in a " +
            "floating player; while the car is moving this plays audio only — say so rather " +
            "than promising a video.",
        parameters = mapOf("query" to Schema.string("What to search for on YouTube"))
    )

    private val pauseMedia = FunctionDeclaration(
        name = "pauseMedia",
        description = "Pause whatever is currently playing.",
        parameters = emptyMap()
    )

    private val nextTrack = FunctionDeclaration(
        name = "nextTrack",
        description = "Skip to the next track.",
        parameters = emptyMap()
    )

    private val playMyUsual = FunctionDeclaration(
        name = "playMyUsual",
        description = "Play the song this person usually asks for or has liked before, e.g. " +
            "\"play my usual\" or \"you know what I like\". If nothing is remembered yet, say so " +
            "and ask what they'd like instead — don't guess a query yourself.",
        parameters = emptyMap()
    )

    private val dislikeCurrentSong = FunctionDeclaration(
        name = "dislikeCurrentSong",
        description = "Call this when someone says they don't like the song currently playing, " +
            "e.g. \"I don't like this song\", \"not this one\", \"skip, I hate this\". This both " +
            "remembers the dislike for next time and skips the track — don't call nextTrack " +
            "separately for the same request.",
        parameters = emptyMap()
    )

    private val takePhoto = FunctionDeclaration(
        name = "takePhoto",
        description = "Take a photo/selfie of the cabin and save it to the phone. Call this " +
            "whenever someone explicitly asks, in whatever language or phrasing — \"take a " +
            "selfie\", \"capture a photo\", \"click a picture\", \"picture lelo\", \"photo " +
            "khinch lo\". There's a visible 3-2-1 countdown and a shutter sound before it " +
            "actually captures, so say something short like \"say cheese\" or \"ready?\" right " +
            "after calling this rather than announcing the photo is already done. Never call " +
            "this unprompted.",
        parameters = mapOf("note" to Schema.string("Optional short caption"))
    )

    private val showPhoto = FunctionDeclaration(
        name = "showPhoto",
        description = "Put the most recent photo you took up on screen. Call this when someone " +
            "asks to see it — \"show me the photo\", \"let me see that\", \"woh photo dikhao\". " +
            "If you haven't taken one yet this session, say so instead of calling this.",
        parameters = emptyMap()
    )

    private val recordClip = FunctionDeclaration(
        name = "recordClip",
        description = "Record a short video clip. Only when someone explicitly asks, and only " +
            "when the car is stopped.",
        parameters = mapOf("seconds" to Schema.integer("Clip length, 3 to 30 seconds"))
    )

    private val describeCabin = FunctionDeclaration(
        name = "describeCabin",
        description = "Find out who is in the car: how many people, roughly where they're sitting, " +
            "and the names of any enrolled cabin members recognised by face right now. Call this " +
            "whenever someone asks who's there, who's in front of the camera, or \"do you know me\".",
        parameters = emptyMap()
    )

    private val express = FunctionDeclaration(
        name = "express",
        description = "Play a one-shot expression on the pet's face. Call this for a momentary " +
            "reaction to something just said or done — not for how someone is generally feeling " +
            "over the conversation (that's reportMood). One of: happy, wink, tongue, surprised, " +
            "sleepy, sad, cry (tears — when asked to cry or something is truly heartbreaking), love, " +
            "angry, excited, sneeze.",
        parameters = mapOf("expression" to Schema.string("The expression name"))
    )

    private val muteMe = FunctionDeclaration(
        name = "muteMe",
        description = "Stop speaking first, unprompted, for a while. Call this whenever someone " +
            "asks for quiet, to be left alone, or not to be talked to for some time — even " +
            "phrased casually, like \"chup ho ja\" or \"give me some peace\". You can still be " +
            "asked a direct question during this time; you just won't start anything yourself.",
        parameters = mapOf("minutes" to Schema.integer("How long to stay quiet for, in minutes"))
    )

    private val watchMe = FunctionDeclaration(
        name = "watchMe",
        description = "Turn on sleepiness and attention watching for a while: the camera checks " +
            "the driver's eyes, yawns, head nodding and where they're looking, and you warn them " +
            "as it gets worse. Call this when someone says they're feeling sleepy or tired, or " +
            "asks you to look after them / keep an eye on them (\"mujhe dekhte rehna\", \"neend " +
            "aa rahi hai, dhyan rakhna\"). Off by default to save battery, so only the driver " +
            "asking turns it on — never call it on your own. Use the minutes they say; if they " +
            "don't say, 15.",
        parameters = mapOf("minutes" to Schema.integer("How long to watch for, in minutes (5, 10, 15…)"))
    )

    private val currentSpeed = FunctionDeclaration(
        name = "currentSpeed",
        description = "The car's speed right now, from the phone's GPS. Call this whenever they " +
            "ask how fast they're going (\"abhi raftaar kitni hai?\", \"what's our speed?\", " +
            "\"kitni speed pe chal rahe hain?\"). Never guess or say you can't measure it.",
        parameters = emptyMap()
    )

    private val stopWatching = FunctionDeclaration(
        name = "stopWatching",
        description = "Stop the sleepiness watching and turn the camera off. Call this when the " +
            "driver says to stop watching or looking after them (\"bas, ab mat dekho\", \"stop " +
            "watching me\", \"I'm fine now\").",
        parameters = emptyMap()
    )

    private val playWithMe = FunctionDeclaration(
        name = "playWithMe",
        description = "Turn on the face-mimicry game — smile at you, wink back, copy a stuck-out " +
            "tongue, hold a stare — for a while. This is the *only* one of your features that " +
            "works even while the car is being driven, but only for someone in the back seat: it " +
            "never reacts to the driver's own face. Call this when a back-seat passenger asks to " +
            "play, make faces, or asks if you can copy them. If it sounds like the driver asking " +
            "for themselves, gently say it's a back-seat-only game instead of calling this.",
        parameters = mapOf("minutes" to Schema.integer("How long to play for, in minutes"))
    )

    private val identifySelf = FunctionDeclaration(
        name = "identifySelf",
        description = "Call this when someone tells you their name for the first time in this " +
            "conversation, e.g. \"I'm Amit\" or \"my name is Priya\". Lets you recognize them on " +
            "future drives. Never ask for a name unprompted — only call this when they volunteer it.",
        parameters = mapOf("name" to Schema.string("The person's first name, as they said it"))
    )

    private val rememberFact = FunctionDeclaration(
        name = "rememberFact",
        description = "Save a short fact or preference about a named, already-identified person " +
            "for future drives — only when it's genuinely worth remembering, like a favourite " +
            "artist, an upcoming event, or something they explicitly asked you to remember. " +
            "Don't call this for every sentence.",
        parameters = mapOf(
            "personName" to Schema.string("Whose fact this is — use their identified name"),
            "fact" to Schema.string("The fact, written short and in third person, e.g. 'likes Arijit Singh'")
        )
    )

    private val reportMood = FunctionDeclaration(
        name = "reportMood",
        description = "Call this on essentially any hint of how the person you're talking to " +
            "feels, in whatever language they say it in — a tired/sleepy word, a stressed/hurried " +
            "one, a sad/down one, laughter or an upbeat word, a bored sigh, a confused question, " +
            "an angry tone. Also call it for how they treat *you*: 'affectionate' when they " +
            "compliment you, thank you, or say something sweet; 'rude' when they insult you or " +
            "snap at you. Err on the side of calling this rather than not; a missed mood is " +
            "worse than an occasional over-eager one. This updates your own face silently; it " +
            "isn't something to speak about.",
        parameters = mapOf(
            "feeling" to Schema.string(
                "One of: happy, excited, proud, stressed, tired, sad, bored, confused, angry, " +
                    "affectionate, rude"
            )
        )
    )

    private val nameThisCar = FunctionDeclaration(
        name = "nameThisCar",
        description = "Call this right after you've asked whose car this is (following a " +
            "just-connected-to-a-new-car hint) and they've answered — e.g. \"it's my Swift\" or " +
            "\"this is Amit's car\". Never call this unprompted; only in direct answer to that " +
            "question.",
        parameters = mapOf("name" to Schema.string("A short name for the car, as they described it"))
    )

    private val startGame = FunctionDeclaration(
        name = "startGame",
        description = "Start a voice game. Call this when someone asks to play, or when you've " +
            "offered a game and they said yes. Games: '20 questions', 'trivia' (optionally with " +
            "a category like Bollywood, cricket, tech, India, music, cars), 'would you rather', " +
            "'rapid fire', 'story' (build a story together), 'guess the song'. The response " +
            "tells you how to host it — follow those rules. Everything is voice only; never " +
            "ask anyone to look at or touch the phone.",
        parameters = mapOf(
            "game" to Schema.string("Which game, e.g. 'trivia' or '20 questions'"),
            "category" to Schema.string("Optional topic for trivia, e.g. 'Bollywood'")
        )
    )

    private val recordRound = FunctionDeclaration(
        name = "recordRound",
        description = "Score one round of the game in progress. Call it every time a round " +
            "ends: winner=human when they got it, winner=emo when you did or they gave up, " +
            "winner=draw for the collaborative games (would you rather, rapid fire, story). " +
            "The app keeps the tally so you don't have to.",
        parameters = mapOf("winner" to Schema.string("One of: human, emo, draw"))
    )

    private val endGame = FunctionDeclaration(
        name = "endGame",
        description = "Stop the game in progress — they asked to stop, the drive is ending, or " +
            "it's run its course. The response gives you the final score to announce in one line.",
        parameters = emptyMap()
    )

    private val setDriveMode = FunctionDeclaration(
        name = "setDriveMode",
        description = "Change how present you are on this drive. Call this when someone asks for " +
            "a mode by name or describes one: 'road trip mode' (chattier, games, trivia), " +
            "'chill mode' (music first, mostly quiet), 'focus mode' (minimal — navigation, " +
            "safety and important things only), or 'normal'/'companion mode'. The setting " +
            "sticks across drives until changed.",
        parameters = mapOf("mode" to Schema.string("One of: chill, companion, road trip, focus"))
    )

    private val rememberPreference = FunctionDeclaration(
        name = "rememberPreference",
        description = "Save a preference or fact about whoever you're talking to, with no name " +
            "attached — the driver who never introduced themselves still deserves to have their " +
            "taste in music remembered. Use this when nobody has identified themselves; use " +
            "rememberFact when they have. Only for things genuinely worth carrying to future " +
            "drives: a favourite artist, a usual route, a game they enjoyed, an upcoming trip. " +
            "Never for anything sensitive — health, money, relationships, anything they'd be " +
            "uncomfortable seeing written down.",
        parameters = mapOf(
            "category" to Schema.string("One of: likes, music, driving, games, people, general"),
            "fact" to Schema.string("The fact, short, e.g. 'likes Arijit Singh' or 'drives to Haldwani most weekends'")
        )
    )

    private val forget = FunctionDeclaration(
        name = "forget",
        description = "Delete what you remember about a topic — call this whenever someone asks " +
            "you to forget something: \"forget what I said about my project\", \"bhool ja\". " +
            "Pass the key word or phrase; every memory mentioning it is erased. The response " +
            "tells you how many were removed. Never argue or ask why.",
        parameters = mapOf("topic" to Schema.string("The word or phrase to forget, e.g. 'project'"))
    )

    private val navigateTo = FunctionDeclaration(
        name = "navigateTo",
        description = "Start turn-by-turn navigation in the phone's maps app. Use for \"take me " +
            "home\", \"navigate to the office\", \"let's go to Haldwani\". Pass a place name " +
            "you know (home, office…) or an address/town as said. If the response says the place " +
            "isn't known, ask for the address once and then call savePlace before trying again.",
        parameters = mapOf("destination" to Schema.string("A known place name, or an address / town"))
    )

    private val findNearby = FunctionDeclaration(
        name = "findNearby",
        description = "Search for something near the car — \"find a petrol pump\", \"is there a " +
            "dhaba nearby\", \"good restaurants around here\". Returns real names, distances and " +
            "ratings to speak back, and puts the full list with photos on screen when parked; it " +
            "does not open a maps app by itself.",
        parameters = mapOf("query" to Schema.string("What to look for, e.g. 'petrol pump'"))
    )

    private val showMap = FunctionDeclaration(
        name = "showMap",
        description = "Show a place on the map with the route, distance and time from here — " +
            "\"show me Jaipur on the map\", \"where is the airport\", \"map dikhao\". For a " +
            "plain how-far question use estimateTrip instead (it shows the map too). Never " +
            "starts navigation.",
        parameters = mapOf("destination" to Schema.string("A known place name, or an address / town"))
    )

    private val webSearch = FunctionDeclaration(
        name = "webSearch",
        description = "Look something up on the live web — news, scores, weather, prices, " +
            "opening hours, facts you aren't sure of or that may have changed. Returns an answer " +
            "to say in your own words; the results also go up on screen when parked. Don't use " +
            "it for places near the car (findNearby) or distances (estimateTrip).",
        parameters = mapOf("query" to Schema.string("A search query, e.g. 'India vs Australia score today'"))
    )

    private val closeScreen = FunctionDeclaration(
        name = "closeScreen",
        description = "Take down whatever is showing on screen — photo, map, list, web page or " +
            "video — when they say \"close it\", \"hide that\", \"band karo\".",
        parameters = emptyMap()
    )

    private val estimateTrip = FunctionDeclaration(
        name = "estimateTrip",
        description = "How far or how long to reach somewhere — \"how far is Jaipur\", \"how " +
            "long till we reach the airport\", \"how much time is left\". A question, never a " +
            "request to go anywhere — this does not start navigation or open a maps app. Always " +
            "measured from the car's current location, which the app already knows — never ask " +
            "them where they are; just call this with the destination.",
        parameters = mapOf("destination" to Schema.string("A known place name, or an address / town"))
    )

    private val savePlace = FunctionDeclaration(
        name = "savePlace",
        description = "Remember a named place so it can be navigated to by name later: \"home " +
            "is 12 Sector 45, Gurgaon\", \"save this as office\". Only when they tell you the " +
            "address — never guess one.",
        parameters = mapOf(
            "name" to Schema.string("The short name, e.g. 'home', 'office', 'mum's place'"),
            "address" to Schema.string("The address or place as they said it")
        )
    )

    private val setReminder = FunctionDeclaration(
        name = "setReminder",
        description = "Set a reminder for later in this drive or after: \"remind me in 20 " +
            "minutes to call Rahul\", \"in an hour, remind me about the parcel\". It fires as " +
            "a spoken line and a notification. Convert hours to minutes yourself.",
        parameters = mapOf(
            "minutes" to Schema.integer("How many minutes from now, 1 to 720"),
            "note" to Schema.string("What to remind them about, short")
        )
    )

    private val callContact = FunctionDeclaration(
        name = "callContact",
        description = "Look up someone in the phone's contacts to call them: \"call Rahul\", " +
            "\"Mummy ko phone lagao\". This does NOT dial — it finds the contact and tells you " +
            "who it found. Ask them to confirm out loud, then call confirmPhoneAction once they " +
            "say yes. If several contacts match, ask which one and call this again with the full name.",
        parameters = mapOf("name" to Schema.string("The contact's name as they said it"))
    )

    private val readMessages = FunctionDeclaration(
        name = "readMessages",
        description = "Read recent incoming messages (WhatsApp, SMS, Telegram…) out loud: \"any " +
            "new messages?\", \"what did Rahul say?\". Only when asked — never read messages " +
            "unprompted. Keep it short, summarize long ones.",
        parameters = mapOf("from" to Schema.string("Optional sender name to narrow to")),
        optionalParameters = listOf("from")
    )

    private val replyToMessage = FunctionDeclaration(
        name = "replyToMessage",
        description = "Reply to someone who recently messaged: \"reply to Rahul, I'm ten minutes " +
            "away\". This does NOT send — it prepares the reply. Read the text back, ask if it's " +
            "okay, then call confirmPhoneAction once they say yes. Write the text in the language " +
            "and script they dictated it in, without adding anything of your own.",
        parameters = mapOf(
            "contact" to Schema.string("Who to reply to, as they said it"),
            "text" to Schema.string("The exact reply to send")
        )
    )

    private val confirmPhoneAction = FunctionDeclaration(
        name = "confirmPhoneAction",
        description = "Actually place the call or send the reply that callContact or " +
            "replyToMessage just prepared. Only after the person clearly said yes to your " +
            "read-back, in their own turn — never in the same turn as callContact or replyToMessage.",
        parameters = emptyMap()
    )

    private val setAlarm = FunctionDeclaration(
        name = "setAlarm",
        description = "Set an alarm in the phone's clock app for a time of day: \"wake me at 6\", " +
            "\"alarm for 7:30 tomorrow\". For \"in 20 minutes\" use setTimer or setReminder instead.",
        parameters = mapOf(
            "hour" to Schema.integer("Hour, 0-23 (24-hour clock)"),
            "minute" to Schema.integer("Minute, 0-59"),
            "label" to Schema.string("Optional short label")
        ),
        optionalParameters = listOf("label")
    )

    private val setTimer = FunctionDeclaration(
        name = "setTimer",
        description = "Start a countdown timer in the phone's clock app: \"timer for 10 minutes\". " +
            "Use setReminder instead when they want to be reminded *about* something.",
        parameters = mapOf(
            "seconds" to Schema.integer("Length in seconds, 1 to 86400"),
            "label" to Schema.string("Optional short label")
        ),
        optionalParameters = listOf("label")
    )

    private val addCalendarEvent = FunctionDeclaration(
        name = "addCalendarEvent",
        description = "Add an event to the phone's calendar: \"meeting with Rahul tomorrow at 3\", " +
            "\"dentist on Friday 11am\". Work out the actual date from today's date (given in your " +
            "instructions). If they gave no time, ask for one rather than guessing.",
        parameters = mapOf(
            "title" to Schema.string("Short event title"),
            "date" to Schema.string("Date as YYYY-MM-DD"),
            "time" to Schema.string("Start time as HH:mm, 24-hour"),
            "durationMinutes" to Schema.integer("Length in minutes, default 60")
        ),
        optionalParameters = listOf("durationMinutes")
    )

    private val all: List<FunctionDeclaration> = listOf(
        playMusic, playVideo, pauseMedia, nextTrack, playMyUsual, dislikeCurrentSong,
        takePhoto, showPhoto, recordClip, describeCabin, express, muteMe, watchMe, stopWatching, currentSpeed, playWithMe,
        identifySelf, rememberFact, reportMood, nameThisCar,
        startGame, recordRound, endGame, setDriveMode, rememberPreference, forget,
        navigateTo, findNearby, estimateTrip, showMap, webSearch, closeScreen, savePlace, setReminder,
        callContact, readMessages, replyToMessage, confirmPhoneAction,
        setAlarm, setTimer, addCalendarEvent
    )

    /** Every tool, for engines that aren't plan-aware. */
    val tool: Tool = Tool.functionDeclarations(all)

    /** What the Free plan can use; the sleepiness watch and its shortcuts are always in. */
    val FREE_TOOL_NAMES: Set<String> = setOf(
        "playMusic", "pauseMedia", "nextTrack", "playMyUsual", "navigateTo", "showMap", "closeScreen",
        "takePhoto", "showPhoto", "express", "muteMe", "watchMe", "stopWatching", "currentSpeed",
        "identifySelf", "savePlace"
    )

    /** The tool set a plan may declare to the model. */
    fun toolFor(limits: PlanLimits): Tool =
        if (limits.allTools) tool else Tool.functionDeclarations(all.filter { it.name in FREE_TOOL_NAMES })

    fun parse(call: FunctionCallPart): PetCommand? {
        fun str(key: String): String? = call.args[key]?.jsonPrimitive?.contentOrNull
        fun int(key: String): Int? = call.args[key]?.jsonPrimitive?.intOrNull

        return when (call.name) {
            "playMusic" -> str("query")?.let { PetCommand.PlayMusic(it) }
            "playVideo" -> str("query")?.let { PetCommand.PlayVideo(it) }
            "pauseMedia" -> PetCommand.PauseMedia
            "nextTrack" -> PetCommand.NextTrack
            "playMyUsual" -> PetCommand.PlayMyUsual
            "dislikeCurrentSong" -> PetCommand.DislikeCurrentSong
            "takePhoto" -> PetCommand.TakePhoto(str("note"))
            "showPhoto" -> PetCommand.ShowLastPhoto
            "recordClip" -> PetCommand.RecordClip(int("seconds") ?: 8)
            "describeCabin" -> PetCommand.DescribeCabin
            "express" -> str("expression")?.let { PetCommand.Express(it) }
            "muteMe" -> PetCommand.Mute((int("minutes") ?: 15).coerceIn(1, 480))
            "watchMe" -> PetCommand.WatchMe((int("minutes") ?: 15).coerceIn(1, 60))
            "stopWatching" -> PetCommand.StopWatching
            "currentSpeed" -> PetCommand.CurrentSpeed
            "playWithMe" -> PetCommand.PlayWithMe((int("minutes") ?: 10).coerceIn(1, 30))
            "identifySelf" -> str("name")?.let { PetCommand.IdentifySelf(it) }
            "rememberFact" -> {
                val personName = str("personName")
                val fact = str("fact")
                if (personName != null && fact != null) PetCommand.RememberFact(personName, fact) else null
            }
            "reportMood" -> Emotion.fromWord(str("feeling"))
                ?.takeIf { it != Emotion.NEUTRAL }
                ?.let { PetCommand.ReportMood(it) }
            "nameThisCar" -> str("name")?.let { PetCommand.NameThisCar(it) }
            "startGame" -> GameKind.fromWord(str("game"))?.let { PetCommand.StartGame(it, str("category")) }
            "recordRound" -> when (str("winner")?.lowercase()) {
                "human" -> PetCommand.RecordRound(RoundWinner.HUMAN)
                "emo" -> PetCommand.RecordRound(RoundWinner.EMO)
                "draw" -> PetCommand.RecordRound(RoundWinner.DRAW)
                else -> null
            }
            "endGame" -> PetCommand.EndGame
            "setDriveMode" -> DrivePersona.fromWord(str("mode"))?.let { PetCommand.SetPersona(it) }
            "rememberPreference" -> str("fact")?.let {
                PetCommand.RememberPreference(MemoryCategory.fromWord(str("category")), it)
            }
            "forget" -> str("topic")?.takeIf { it.isNotBlank() }?.let { PetCommand.Forget(it) }
            "navigateTo" -> str("destination")?.takeIf { it.isNotBlank() }?.let { PetCommand.NavigateTo(it) }
            "findNearby" -> str("query")?.takeIf { it.isNotBlank() }?.let { PetCommand.FindNearby(it) }
            "estimateTrip" -> str("destination")?.takeIf { it.isNotBlank() }?.let { PetCommand.EstimateTrip(it) }
            "showMap" -> str("destination")?.takeIf { it.isNotBlank() }?.let { PetCommand.ShowMap(it) }
            "webSearch" -> str("query")?.takeIf { it.isNotBlank() }?.let { PetCommand.WebSearch(it) }
            "closeScreen" -> PetCommand.CloseScreen
            "savePlace" -> {
                val name = str("name")
                val address = str("address")
                if (!name.isNullOrBlank() && !address.isNullOrBlank()) PetCommand.SavePlace(name, address) else null
            }
            "setReminder" -> str("note")?.let {
                PetCommand.SetReminder((int("minutes") ?: 10).coerceIn(1, 720), it)
            }
            "callContact" -> str("name")?.takeIf { it.isNotBlank() }?.let { PetCommand.CallContact(it) }
            "readMessages" -> PetCommand.ReadMessages(str("from")?.takeIf { it.isNotBlank() })
            "replyToMessage" -> {
                val contact = str("contact")
                val text = str("text")
                if (!contact.isNullOrBlank() && !text.isNullOrBlank()) PetCommand.ReplyToMessage(contact, text) else null
            }
            "confirmPhoneAction" -> PetCommand.ConfirmPhoneAction
            "setAlarm" -> {
                val hour = int("hour")
                val minute = int("minute") ?: 0
                if (hour != null && hour in 0..23 && minute in 0..59) {
                    PetCommand.SetAlarm(hour, minute, str("label")?.takeIf { it.isNotBlank() })
                } else null
            }
            "setTimer" -> int("seconds")?.takeIf { it in 1..86_400 }?.let {
                PetCommand.SetTimer(it, str("label")?.takeIf { l -> l.isNotBlank() })
            }
            "addCalendarEvent" -> {
                val title = str("title")
                val start = parseStart(str("date"), str("time"))
                if (!title.isNullOrBlank() && start != null) {
                    PetCommand.AddCalendarEvent(title, start, (int("durationMinutes") ?: 60).coerceIn(5, 24 * 60))
                } else null
            }
            else -> null
        }
    }

    private val DATE = Regex("""(\d{4})-(\d{1,2})-(\d{1,2})""")
    private val TIME = Regex("""(\d{1,2}):(\d{2})""")

    /** Hand-rolled rather than `java.time`: minSdk 24. Range checks only — a 31 Feb gets
     *  normalized by [java.util.Calendar] downstream, and the read-back is how they'd catch it. */
    private fun parseStart(date: String?, time: String?): LocalStart? {
        val d = date?.trim()?.let { DATE.matchEntire(it) }?.groupValues ?: return null
        val t = time?.trim()?.let { TIME.matchEntire(it) }?.groupValues ?: return null
        val start = LocalStart(d[1].toInt(), d[2].toInt(), d[3].toInt(), t[1].toInt(), t[2].toInt())
        return start.takeIf { it.month in 1..12 && it.day in 1..31 && it.hour in 0..23 && it.minute in 0..59 }
    }
}
