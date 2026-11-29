package com.menter.treatmentvault

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import com.menter.treatmentvault.ui.TreatmentVaultApp
import com.menter.treatmentvault.ui.screens.RecordingExportPicker

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { RecordingExportPicker { TreatmentVaultApp() } }
    }
}
