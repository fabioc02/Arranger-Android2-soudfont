package com.example.ui.validation

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.MidiState

@Composable
fun MidiDiagnosticPanel() {
    Column(
        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Text("MIDI Diagnostic (Hardware Test)", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        
        Text("Total Input Ports in MidiState: ${MidiState.midiInputPorts.size}", fontSize = 12.sp)
        
        MidiState.midiInputPorts.forEachIndexed { index, port ->
            Text("Port $index: portNumber=${port.portNumber}", fontSize = 11.sp)
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { 
                    com.example.domain.midi_core.MidiDispatcher.sendNoteOn(0, 60, 100)
                },
                modifier = Modifier.weight(1f).height(38.dp),
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) {
                Text("Note On (Ch 1, C4)", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Button(
                onClick = { 
                    com.example.domain.midi_core.MidiDispatcher.sendNoteOff(0, 60, 0)
                },
                modifier = Modifier.weight(1f).height(38.dp),
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) {
                Text("Note Off (Ch 1, C4)", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = { 
                    com.example.domain.midi_core.MidiDispatcher.sendProgramChange(0, 0, 112, 0)
                },
                modifier = Modifier.weight(1f).height(38.dp),
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) {
                Text("PC: 0 (Ch 1)", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            
            Button(
                onClick = { 
                    com.example.domain.midi_core.MidiDispatcher.sendControlChange(0, 7, 100)
                },
                modifier = Modifier.weight(1f).height(38.dp),
                contentPadding = PaddingValues(horizontal = 8.dp)
            ) {
                Text("Vol: 100 (Ch 1)", fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
