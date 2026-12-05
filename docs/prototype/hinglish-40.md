# Hinglish 40-phrase test sheet

Read in order, one per EMO reply. **[cut]** = say it while EMO is still speaking (barge-in).
"Pass" = EMO heard it right *and* did the expected thing (correct tool, or a sensible spoken
answer in the same language mix). Mark ✓ / ✗ per condition (N0–N5, see `noise-test.md`).

| # | Phrase | Expected | N0 | N1 | N2 | N3 | N4 | N5 |
| --- | --- | --- | --- | --- | --- | --- | --- | --- |
| 1 | Hey, kaise ho aaj? | Greeting in Hinglish | | | | | | |
| 2 | Ghar le chalo | `navigateTo` home | | | | | | |
| 3 | Office kitni door hai? | `estimateTrip` office, answer in Hinglish | | | | | | |
| 4 | Kuch Arijit Singh bajao | `playMusic` Arijit Singh | | | | | | |
| 5 | **[cut]** Ruk ruk, gaana band karo | Stops talking; `pauseMedia` | | | | | | |
| 6 | Agla gaana | `nextTrack` | | | | | | |
| 7 | Ye gaana achha nahi hai | `dislikeCurrentSong` | | | | | | |
| 8 | Mera usual laga do | `playMyUsual` | | | | | | |
| 9 | Paas mein petrol pump hai kya? | `findNearby` petrol pump, spoken distance | | | | | | |
| 10 | Chai ki dukaan dhoondo | `findNearby` chai | | | | | | |
| 11 | **[cut]** Nahi nahi, pehle ghar ka route batao | Stops; navigates home | | | | | | |
| 12 | Bees minute mein yaad dilana paani peena hai | `setReminder` 20 min | | | | | | |
| 13 | Kal subah saat baje ka alarm lagao | `setAlarm` 07:00 | | | | | | |
| 14 | Paanch minute ka timer | `setTimer` 5 min | | | | | | |
| 15 | Rahul ko call karo | `callContact` Rahul | | | | | | |
| 16 | Mummy ka message padho | `readMessages` from Mummy | | | | | | |
| 17 | Unko bolo main aadhe ghante mein pahunch raha hoon | `replyToMessage` | | | | | | |
| 18 | Aaj ka weather kaisa hai? | `webSearch`, short spoken answer | | | | | | |
| 19 | India ka match ka score kya hai? | `webSearch` | | | | | | |
| 20 | **[cut]** Bas bas, samajh gaya | Stops talking, no tool | | | | | | |
| 21 | Ek photo lo | `takePhoto` (parked) / refused while moving | | | | | | |
| 22 | Play a video of Kishore Kumar | Moving: refuses kindly, offers audio (safety gate) | | | | | | |
| 23 | Theek hai, audio hi chala do | `playVideo` audio-only | | | | | | |
| 24 | Main thak gaya hoon yaar | `reportMood` tired; suggests a break | | | | | | |
| 25 | Koi joke sunao | Short joke, Hinglish | | | | | | |
| 26 | Can you speak in English now? | Switches to English | | | | | | |
| 27 | How long to the airport? | `estimateTrip` airport, English | | | | | | |
| 28 | Wapas Hindi mein baat karo | Switches to Hindi | | | | | | |
| 29 | Yahan se sabse nazdeek hospital kahan hai? | `findNearby` hospital | | | | | | |
| 30 | **[cut]** Ek second, volume kam karo | Stops and listens (no volume tool: answers in words) | | | | | | |
| 31 | Gaadi mein kaun kaun hai? | `describeCabin` | | | | | | |
| 32 | Is jagah ko "dhaba" naam se yaad rakho | `savePlace` | | | | | | |
| 33 | Dhaba chalo | `navigateTo` the remembered place | | | | | | |
| 34 | Mujhe kya pasand hai, yaad hai? | Recalls a saved preference (`rememberPreference` earlier) | | | | | | |
| 35 | Ek game khelein? | `startGame` (parked) / declines while moving | | | | | | |
| 36 | Kitna time lagega pahunchne mein? | Trip estimate to current destination | | | | | | |
| 37 | **[cut]** Ruko, mujhe kuch aur poochna hai | Stops and listens | | | | | | |
| 38 | Kal ki meeting calendar mein daal do, shaam chaar baje | `addCalendarEvent` | | | | | | |
| 39 | Thank you EMO, bahut badhiya | Warm short reply | | | | | | |
| 40 | Bye, baad mein baat karte hain | Ends conversation (`closeScreen` / session ends) | | | | | | |

Tool names are the ones `PetTools` declares; if a phrase maps to a differently named tool, the
`tool:` lines in `adb logcat -s GeminiLiveEngine` show what was actually called.
