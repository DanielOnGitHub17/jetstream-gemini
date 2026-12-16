package dev.jetstream.app.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dev.jetstream.app.voice.VoiceIdentity
import kotlinx.coroutines.launch

/** Set up, record again or delete the user's voice. Shows nothing in a build that has no speaker model. */
@Composable
fun VoiceCard(voice: VoiceIdentity) {
    val setup by voice.setup.collectAsStateWithLifecycle()
    if (!setup.supported) return
    val scope = rememberCoroutineScope()
    Card {
        Title("Your voice")
        val sentence = setup.sentence
        if (sentence == null) {
            Hint(
                "Read three sentences aloud so that JetStream can tell your voice from other people's and from the television. " +
                    "Requests in another voice are then shown to you instead of carried out, and you can allow a risky press by saying \"Allow JetStream to do it\". " +
                    "This is a hint, not a lock: a recording of you, or someone who sounds like you, may pass.",
            )
            Hint("A numerical summary of your voice is kept on this device, encrypted. The recordings are not kept, and neither is sent anywhere.")
            if (setup.enrolled) Text("Your voice is set up.", color = MaterialTheme.colorScheme.primary)
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (setup.enrolled) {
                    FilledTonalButton(onClick = voice::startSetup) { Text("Record again") }
                    Spacer(Modifier.width(8.dp))
                    TextButton(onClick = voice::delete) { Text("Delete my voice") }
                } else {
                    Button(onClick = voice::startSetup) { Text("Set up my voice") }
                }
            }
        } else {
            Hint("Sentence ${setup.taken + 1} of ${setup.needed}. Press Record, then read it aloud from where you usually talk to the tablet.")
            Text(sentence, style = MaterialTheme.typography.titleLarge)
            Spacer(Modifier.height(8.dp))
            setup.message?.let { Text(it, color = MaterialTheme.colorScheme.primary) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Button(onClick = { scope.launch { voice.record() } }, enabled = !setup.recording) {
                    Text(if (setup.recording) "Recording for 6 seconds…" else "Record")
                }
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = voice::cancelSetup, enabled = !setup.recording) { Text("Cancel") }
            }
        }
    }
}
