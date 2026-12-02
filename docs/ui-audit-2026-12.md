# UI audit, December 2026

Scope: every Compose screen, dialog, sheet, menu, the chat bubble and Markdown rendering, the
model download and progress UI, and the settings pages of the app at commit `3f70d18`.
Out of scope (separate work): the launcher icon and `branding/`, and the contents of the
recommended-model list (layout bugs of the Models screen itself are in scope).

## Method

- Read all Compose sources under `android/app/src/main/kotlin/dev/lomio/ui` plus the activity,
  manifest, theme and the three string files (English, Russian, Ukrainian: same localizable keys and
  format argument types; plural forms and wording vary by language).
- Opened the CI screenshots of the latest run (branch `ci-screenshots`, folder `pr-48/44998031364`)
  in light and dark: chat (streaming, Markdown, table, versions, vision, editing, context meter,
  menus, dialogs, sheets), drawer, models (cards, downloads), Hugging Face search and repo,
  model settings, settings (all sections), API server, storage, search, benchmark, onboarding,
  tablet, landscape, RTL, Russian and Ukrainian. Also the emulator shots `e2e_*`, the only ones
  with real system bars and a real keyboard.
- Traced the states by reading: empty, loading, streaming, error, long text, large font,
  landscape, tablet, keyboard open, edge-to-edge insets, system bars, TalkBack labels, back
  handling and rotation.
- The baseline images are historical references, not verification of the fixes. The review
  also compared the pinned main Roborazzi artifacts and measured the chat gap in the
  1080 × 2400 emulator reference: 63 px below the composer without the IME, 55 px above it
  while streaming with the IME. No Gradle or emulator ran locally.

Severity: P0 crash or unusable, P1 core flow broken, P2 visible bug, P3 polish. No P0 or P1
was found on the pinned base. The review found a P1 defect in the initial delete-confirmation
patch (UI-04) and a separate P1 CI compile failure. Evidence lines in the table refer to
`3f70d18` unless noted. Unqualified baseline screenshot names come from
`ci-screenshots:pr-48/44998031364/`. Fixed marks changes in the patch, not a final CI verdict.

## Findings

| Id | Sev | Screen / state | Problem | Evidence | Test | Status |
|---|---|---|---|---|---|---|
| UI-01 | P2 | Any screen except chat; rotation, font-size or dark-mode change | The back stack lived in `remember`: after a configuration change the user was thrown back to the chat, and a model-settings page lost its place although the model id was saved. | `ui/LomioRoot.kt:104` | `BackStackTest`; actual Settings recreation in `UiAuditDeviceTest`, `e2e_audit_settings_rotated_*` | fixed |
| UI-02 | P2 | Search, HF search, Settings text fields, Model settings, drawer search; keyboard open | With `enableEdgeToEdge()` the window no longer resizes for the keyboard (`adjustResize` has no effect), and only the chat had `imePadding()`. Lists end behind the keyboard and a focused field near the bottom can be covered. **Unconfirmed on a device**, derived from `MainActivity.kt:33` and the single `imePadding` use at `ui/chat/ChatScreen.kt:276`. | code | `UiAuditDeviceTest` checks real drawer query and result selection on a short landscape phone with the IME open in both themes | fixed |
| UI-03 | P2 | All screens; app theme differs from the system theme | `enableEdgeToEdge()` picks the status and navigation bar icon colour from the system theme. With "Dark" chosen on a light phone (or the reverse) the clock and battery icons are dark on dark. **Unconfirmed on a device.** | `MainActivity.kt:33` | `ThemeModeTest`; `UiAuditDeviceTest` checks real system-bar icon flags with the opposite system theme, both directions | fixed |
| UI-04 | P1 | Chat, top-bar menu → Delete | Deleted the whole chat at once. The initial confirmation patch could instead delete another chat opened with a launcher shortcut. The modal now snapshots its title and ID, closes on a switch and passes the original ID to the guarded delete action. | `ui/chat/ChatScreen.kt:269` | `UiAuditTest.deleteChatAsksFirst{Light,Dark}` and Cancel/chat-switch tests, `chat_delete_chat_*`; actual same-activity shortcut in `UiAuditDeviceTest` | fixed |
| UI-05 | P2 | Models, trash button on a downloaded model | Removed a multi-GB file at once, no confirmation (Storage asks). | `ui/models/ModelsScreen.kt:375`, `ui/models/ModelsViewModel.kt:133` | `UiAuditTest.deleteModelAsksFirst{Light,Dark}`, screenshots `models_delete_dialog_*` | fixed |
| UI-06 | P2 | Chat, model picker sheet, many downloaded models or large text | The sheet content did not scroll: models and "Manage models" below the sheet's height were unreachable. **Unconfirmed in a screenshot** (CI shows two models only). | `ui/chat/ChatScreen.kt:663` | `UiAuditTest.modelPickerScrollsWithManyModels{Light,Dark}`, `chat_model_picker_many_*` | fixed |
| UI-07 | P2 | Chat top bar, long model name | The name text took all the width and the chevron (and nothing else) was measured with zero width, so the "tap to change model" cue vanished. **Unconfirmed in a screenshot.** | `ui/chat/ChatScreen.kt:236-243` | `UiAuditTest.longModelNameKeepsChevron{Light,Dark}`, screenshots `chat_long_model_name_*` | fixed |
| UI-08 | P3 | Chat top bar, model state | State (loaded, loading, failed) was a coloured dot only; hard-coded green and amber. Now also announced as text (existing strings). The dot colours stay (semantic colours the Material scheme lacks). | `ui/chat/ChatScreen.kt:726-735` | `UiAuditTest.modelStateIsAvailableAsText` | fixed |
| UI-09 | P2 | Chat, message footer and version switcher; attachment chip | Footer buttons were 36dp, version arrows 32dp (the `size` modifier shrinks the IconButton touch target), the remove-attachment cross 24dp. The title area of the top bar had no 48dp height or button role. The enlarged footer now wraps in groups, and the 48dp attachment target no longer clips the icon or loses its name. | `ui/chat/MessageViews.kt:212,234,248`, `ui/chat/ChatScreen.kt:718` | `UiAuditTest` verifies six disjoint 48dp targets and enabled Regenerate at 320/360dp and 2× font in both themes. `ScreenshotTest.chatVision{Light,Dark}` verifies the attachment target, accessible name and removal. | fixed |
| UI-10 | P3 | Chat empty states ("Browse models", "Load a model", "Loading"); landscape or large text | Fixed-height centred column: buttons below the fold were cut off, with no way to scroll. | `ui/chat/ChatScreen.kt:769` | `UiAuditTest.emptyStateScrollsInLandscape{Light,Dark}`, `chat_no_models_landscape_*` | fixed |
| UI-11 | P2 | Search results | The role prefix ran into the text: "You:Plan three days…", "Reply:…Day 1". The resource has a trailing space that aapt trims. | `search_results_light.png`, `ui/search/SearchScreen.kt:181` | `UiAuditTest.searchResultSeparatesRoleFromText`, screenshots `search_results_*` | fixed |
| UI-12 | P2 | Search, between typing and the answer | The page flashed "0 messages" before a result. After a successful search, prior results could remain selectable under new input until debounce and lookup completed. Pending input now has no count or results. | `ui/search/SearchScreen.kt:135` | `SearchStatesTest` with virtual debounce and late Room emission; `UiAuditTest.searchInFlightShowsNoCountOrStaleHits{Light,Dark}`, `search_pending_after_hits_*` and `search_settled_no_match_*` | fixed |
| UI-13 | P2 | About; large text, landscape | Not scrollable: the licence and source lines are cut off. No width cap on tablets. | `ui/about/AboutScreen.kt:33` | `UiAuditTest.aboutScrolls{Light,Dark}` reaches license and source at 2× in short landscape, `about_large_font_*` | fixed |
| UI-14 | P2 | Settings (all switches) | Title and switch were separate nodes: TalkBack read an unnamed "switch, on", and only the switch itself took touches. (The API-server rows already did this correctly.) Same for the per-model "memory-map" switch. | `ui/settings/SettingsScreen.kt:341`, `ui/settings/OverrideControls.kt:127` | `UiAuditTest` tests global labels and tapping the per-model switch row to create an override, then resetting independently, `model_settings_mmap_override_*` | fixed |
| UI-15 | P3 | Settings and model settings sliders | Sliders had no accessible name. The reset button of an overridden value was 40dp. | `ui/settings/SettingsScreen.kt:361`, `ui/settings/OverrideControls.kt:77` | `UiAuditTest.settingsSliderIsNamed` | fixed |
| UI-16 | P2 | Models, download in progress / queued / paused; Russian, Ukrainian, large text | The progress line shared a row with Pause and Cancel and was squeezed into a narrow column (`ru_models_light.png`, "43% · 1,02 ГБ из 2,37 ГБ · на паузе" wraps at three characters per line with large text). | `models_downloads_light.png`, `ru_models_light.png`, `ui/models/ModelsScreen.kt:333-353` | `UiAuditTest` captures English downloading and Russian/Ukrainian paused and queued states at large font in both themes, `models_downloads_large_font_*`, `ru_models_{paused,queued}_large_font_*`, `uk_models_{paused,queued}_large_font_*` | fixed |
| UI-17 | P3 | Storage; tablet, landscape | `fillMaxSize().widthIn(max = 720.dp)`: the parent's fixed width wins, the cap did nothing and the list stretched over the whole window. **No existing screenshot.** | `ui/storage/StorageScreen.kt:193` | `UiAuditTest.storageTablet{Light,Dark}`, `storage_tablet_*` | fixed |
| UI-18 | P2 | Chat; always (gesture or 3-button navigation), keyboard open or closed | The bottom system-bar inset was counted twice: Scaffold's content padding and the composer's own `navigationBarsPadding()`. Removing only the bottom Scaffold inset hid snackbars behind three-button navigation and left a double side inset in landscape. The composer now occupies the Scaffold bottom-bar slot, and the snackbar clears both that slot and the IME. | `e2e_1_loading.png`, `e2e_2_streaming.png` (emulator: band under the composer; gap above the keyboard), `ui/chat/ChatScreen.kt:276,536` | `UiAuditDeviceTest`, controlled streaming and error fixtures with the real IME open/closed, both navigation modes and themes, plus landscape side bars. `EndToEndChatTest` separately runs real inference. | fixed |
| UI-19 | P2 | Models cards and recommended cards | The size, quantisation and context tags were `AssistChip(onClick = {})`: tappable, with a ripple, announced as buttons, and doing nothing. Replaced by a read-only tag with the same outline. | `models_light.png`, `ui/models/ModelsScreen.kt:220,323` | screenshots `models_*`, `ru_models_light` | fixed |
| UI-20 | P3 | Chat composer | No sentence capitalisation (the Compose default is none). | `ui/chat/ChatScreen.kt:588` | none (keyboard option) | fixed |
| UI-21 | P3 | Settings, Hugging Face token field | Plain text keyboard with suggestions for a secret. | `ui/settings/SettingsScreen.kt:195` | none (keyboard option) | fixed |
| UI-22 | P3 | Settings, Export / Import buttons; Benchmark profile chips | Plain rows: a button is cut off with long translations or large text. Now wrap. | `ui/settings/SettingsScreen.kt:175`, `ui/bench/BenchmarkScreen.kt:81` | `settings_data_*`, `benchmark_*` screenshots | fixed |
| UI-23 | P3 | Model settings, Benchmark, About on tablets | No width cap (Settings has one). | `ui/models/ModelSettingsScreen.kt:149`, `ui/bench/BenchmarkScreen.kt:70` | `UiAuditTest.aboutScrolls*` for About; the others share `readableWidth` | fixed |
| UI-24 | P3 | Storage summary legend | The "Free" swatch is almost the card colour (non-text contrast below 3:1); its first outline also missed 3:1. The existing stronger outline meets 3:1 against both the card and the swatch fill in both fixed themes. | `storage_light.png`, `ui/storage/StorageScreen.kt:294` | `UiAuditTest.storageTablet{Light,Dark}` asserts contrast, `storage_tablet_*` | fixed |
| UI-25 | P3 | Onboarding, download failed | The two buttons had different heights (52dp and 40dp), then 52dp and 44dp with the gap inside the minimum. The gap is now outside both 52dp minimums. | `onboarding_5_failed_light.png`, `ui/onboarding/OnboardingScreen.kt:392` | `ScreenshotTest.onboardingFailed{Light,Dark}` checks both 52dp visible button bounds, `onboarding_5_failed_*` | fixed |
| UI-26 | P2 | Drawer search | The fixed header left no room for search results on short windows, especially with the keyboard open. Navigation, search and results now scroll in one IME-aware viewport. | `ui/drawer/DrawerContent.kt:135` | `UiAuditDeviceTest.drawerSearchWithImeAndRotationWithOppositeSystemTheme`, `e2e_audit_drawer_ime_*` | fixed |
| UI-27 | P3 | Chat, waiting for the first token | The three dots had no description for TalkBack. | `ui/chat/MessageViews.kt:410` | none | fixed |
| UI-28 | P3 | Statistics line under replies | `tok · tok/s · TTFT ms` is hard-coded English in every language (`ru_chat_light.png`). | `ui/chat/MessageViews.kt:444-451` | n/a | deferred: technical units, a localised format needs product wording for three languages |
| UI-29 | P3 | Whole app, theme override | The window background comes from the system theme (`values/themes.xml`, `values-night/themes.xml`): with the app theme overridden, a mismatching colour can show for a frame while the window resizes. **Unconfirmed.** | `res/values/themes.xml:3` | n/a | deferred: needs a runtime window-background switch, cannot be checked without a device |
| UI-30 | P3 | Lists on every screen with a transparent navigation bar | Scrolling content stops at the navigation bar instead of passing behind it. | `e2e_4_storage.png` | n/a | deferred: cosmetic, touches every screen's padding, no way to verify without an emulator |
| UI-31 | P3 | Drawer chat rows | Rename, pin, export and delete are reachable only by long press (it has a TalkBack label, but nothing shows it to a sighted user). | `ui/drawer/DrawerContent.kt:229` | n/a | deferred: interaction design decision |
| UI-32 | P3 | Chat, "Stopped" note | A user-initiated stop is drawn in error red. | `chat_*` ru/uk screenshots, `ui/chat/MessageViews.kt:173,423` | n/a | deferred: product decision on tone |
| UI-33 | P3 | Hugging Face search results | The download and like counts are bare icons followed by numbers (no words for TalkBack), and a query with no result shows an empty page with no message. | `hf_search_light.png`, `ui/models/HfSearchScreen.kt:117-136` | n/a | deferred: needs new strings in three languages and a "searched" flag in the view model |
| UI-34 | P3 | Chat; dialogs for deleting a message and the top-bar menu | Their open state is `remember`, not saved: lost on rotation. | `ui/chat/ChatScreen.kt:206` | n/a | deferred: the message object is not saveable; the cost is one extra tap |
| UI-35 | P3 | Onboarding option card; large text | The "Recommended" tag sits on the title row and may overflow with a long title and large text. **Unconfirmed.** | `ui/onboarding/OnboardingScreen.kt:275-289` | n/a | deferred: unconfirmed |

## Checked and found fine

Dark colours (every screenshot pair), the code theme contrast (unit-tested already), Markdown
tables and code blocks (edge fade, horizontal scroll), RTL, plural forms, the permanent drawer
on tablets, the system-prompt and token fields (`LocalTextField` keeps its own state), the
API-server section (labelled toggles, live regions), onboarding (`safeDrawingPadding`),
the string files (no missing localizable key or format argument type).

## Verification

The initial patch's unit job failed to compile two Compose test imports in Actions run
`46980115428`; the emulator and screenshot jobs were skipped. The imports are removed.
The final CI run must pass unit tests and debug APK assembly, the API 35 emulator tests,
and screenshot publication. Compare the final Roborazzi frames with pinned main and the
real-IME contrast and inset frames with the historical emulator references. Record the final
run and visual review in the pull request. No new final-head image is implied by this audit.

The fixed palettes give the Free swatch outline 3.85:1 (light) and 5.17:1 (dark) against the
card, and 3.47:1 and 3.90:1 against the swatch fill. The test measures the same colors.
