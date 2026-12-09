package com.amit.emopal.domain

import com.amit.emopal.domain.command.PetCommand
import com.amit.emopal.domain.service.FillerCategory
import com.amit.emopal.domain.service.OnDeviceIntents
import com.amit.emopal.domain.service.TurnKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class OnDeviceIntentsTest {
    private fun s(text: String, places: List<String> = emptyList()) = OnDeviceIntents.shortcut(text, places)

    @Test fun sleepy_variants_start_watching() {
        assertEquals(PetCommand.WatchMe(15), s("मुझे नींद आ रही है।"))
        assertEquals(PetCommand.WatchMe(15), s("Mujhe neend aa rahi hai."))
        assertEquals(PetCommand.WatchMe(15), s("mujhe neend lag rahi hai"))
        assertEquals(PetCommand.WatchMe(15), s("मुझे नींद लग रही है"))
        assertEquals(PetCommand.WatchMe(15), s("aankh lag rahi hai yaar"))
        assertEquals(PetCommand.WatchMe(15), s("I am feeling sleepy"))
        assertEquals(PetCommand.WatchMe(15), s("मुझे ऊंघ आ रही है"))
    }

    @Test fun negated_sleepy_is_ignored() {
        assertNull(s("अब मुझे नींद नहीं आ रही है।"))
        assertNull(s("nahi-nahi, abhi main theek hoon."))
        assertNull(s("नहीं-नहीं, अभी मैं ठीक हूँ।"))
        assertNull(s("mujhe neend nahi aa rahi"))
        assertNull(s("I am not sleepy"))
    }

    @Test fun mute_phrases() {
        assertEquals(PetCommand.Mute(10), s("अच्छा, अब रुक जाओ। हमारी बातें मत सुनिए।"))
        assertEquals(PetCommand.Mute(10), s("Thodi der ke liye chup ho jao yaar"))
        assertEquals(PetCommand.Mute(10), s("चुप रहो"))
    }

    @Test fun speed_and_pause() {
        assertEquals(PetCommand.CurrentSpeed, s("abhi raftaar kitni hai?"))
        assertEquals(PetCommand.CurrentSpeed, s("क्या आप हमारी स्पीड भी बता सकते हैं?"))
        assertEquals(PetCommand.PauseMedia, s("पॉज कर दो।"))
        assertEquals(PetCommand.PauseMedia, s("pause karo"))
        assertNull(s("speed badhao"))
    }

    @Test fun speed_and_pause_ignore_look_alikes() {
        assertNull(s("क्या आप स्पीड बढ़ा सकते हैं"))
        assertNull(s("speed limit kya hai"))
        assertNull(s("how to increase speed of the video"))
        assertNull(s("एक पोज दो"))
        assertNull(s("photo ke liye pose do"))
        assertEquals(PetCommand.CurrentSpeed, s("what is my speed"))
    }

    @Test fun navigate_needs_imperative() {
        assertNull(s("kal office jana hai", listOf("Office")))
        assertNull(s("gym jana hai", listOf("Gym")))
    }

    @Test fun navigate_home_only_with_known_place() {
        assertEquals(PetCommand.NavigateTo("Ghar"), s("ghar le chalo", listOf("Ghar")))
        assertNull(s("Ghar le chalo aur kuch Arijit bajao", listOf("Ghar")))
        assertNull(s("ghar le chalo", emptyList()))
        assertNull(s("ghar se office le chalo", listOf("Ghar", "Office")))
        assertNull(s("ghar ki yaad aa rahi hai", listOf("Ghar")))
    }

    @Test fun long_or_compound_utterances_do_not_shortcut() {
        assertNull(s("mujhe neend aa rahi hai aur gaana bajao"))
        assertNull(s("mujhe neend aa rahi hai lekin ek do teen char paanch chhe saat aath"))
    }

    @Test fun classify_commands() {
        assertEquals(TurnKind.Command(FillerCategory.MUSIC), OnDeviceIntents.classify("Play a video of Kishore Kumar"))
        assertEquals(TurnKind.Command(FillerCategory.NAVIGATE), OnDeviceIntents.classify("यहां से आगरा कितने किलोमीटर है?"))
        assertEquals(TurnKind.Command(FillerCategory.SEARCH), OnDeviceIntents.classify("आज क्रिप्टो मार्केट क्रैश क्यों हुई?"))
        assertEquals(TurnKind.Command(FillerCategory.PHOTO), OnDeviceIntents.classify("ek photo lo hamari"))
        assertEquals(TurnKind.Command(FillerCategory.PHONE), OnDeviceIntents.classify("Rahul ko call karo"))
        assertEquals(TurnKind.Command(FillerCategory.GENERIC), OnDeviceIntents.classify("10 minute baad yaad dila dena"))
    }

    @Test fun classify_chat() {
        assertEquals(TurnKind.Chat, OnDeviceIntents.classify("आज मेरा दिन बहुत खराब निकला।"))
        assertEquals(TurnKind.Chat, OnDeviceIntents.classify("Main tere barabar ka hoon mere saath mazaak karega?"))
    }
}
