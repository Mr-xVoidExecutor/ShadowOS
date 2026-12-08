package com.openvoicechanger.android

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.openvoicechanger.android.audio.NativeRealtimeVoiceClient
import com.openvoicechanger.android.cloud.CloudVmScreen
import com.openvoicechanger.android.camera.VirtualCameraScreen
import org.json.JSONObject

private val BG = Color(0xFF07131B)
private val PANEL = Color(0xCC102B38)
private val CYAN = Color(0xFF23C4F8)
private val MUTED = Color(0xFF91AAB6)
private val MINT = Color(0xFF4DE0B5)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.rgb(7,19,27)
        window.navigationBarColor = android.graphics.Color.rgb(7,19,27)
        setContent { ShadowOSApp() }
    }
}

@Composable
private fun ShadowOSApp() {
    val context = LocalContext.current
    val prefs = remember { context.getSharedPreferences("shadowos", Context.MODE_PRIVATE) }
    var tab by remember { mutableStateOf("Home") }
    var section by remember { mutableStateOf("Effects") }
    var url by remember { mutableStateOf(prefs.getString("server_url", "") ?: "") }
    var status by remember { mutableStateOf("Disconnected") }
    var activeModel by remember { mutableStateOf("No model selected") }
    var latency by remember { mutableStateOf("--") }
    var level by remember { mutableFloatStateOf(0f) }
    var pitch by remember { mutableFloatStateOf(0f) }
    var formant by remember { mutableFloatStateOf(0f) }
    var index by remember { mutableFloatStateOf(.75f) }
    var filter by remember { mutableFloatStateOf(3f) }
    var rms by remember { mutableFloatStateOf(.25f) }
    var protect by remember { mutableFloatStateOf(.33f) }
    var f0 by remember { mutableStateOf("pm") }
    var bypass by remember { mutableStateOf(false) }
    var gate by remember { mutableStateOf(true) }
    var reverb by remember { mutableStateOf(false) }
    var echo by remember { mutableStateOf(false) }
    var robot by remember { mutableStateOf(false) }
    var compressor by remember { mutableStateOf(false) }
    var saver by remember { mutableStateOf(true) }
    var silence by remember { mutableFloatStateOf(-52f) }
    var rate by remember { mutableStateOf("40000") }
    var chunk by remember { mutableStateOf("4096") }
    var picked by remember { mutableStateOf<Uri?>(null) }
    var presets by remember { mutableStateOf(listOf("Natural","Deep Voice","Bright","Radio","Character")) }
    var preset by remember { mutableStateOf("Natural") }
    var presetName by remember { mutableStateOf("") }
    var showSave by remember { mutableStateOf(false) }
    var client by remember { mutableStateOf<NativeRealtimeVoiceClient?>(null) }
    var pending by remember { mutableStateOf(false) }

    val mic = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok && pending) {
            pending = false
            connectNative(context,url,rate.toIntOrNull() ?: 40000,chunk.toIntOrNull() ?: 4096,{client=it},{status=it},{status=it},{activeModel=it},{latency=it},{level=it})
        } else { pending=false; status="Microphone permission denied" }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { picked=it }

    fun start() {
        if (url.isBlank()) { tab="More"; section="Settings"; status="Enter backend URL first"; return }
        if (ContextCompat.checkSelfPermission(context,Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED) {
            connectNative(context,url,rate.toIntOrNull() ?: 40000,chunk.toIntOrNull() ?: 4096,{client=it},{status=it},{status=it},{activeModel=it},{latency=it},{level=it})
        } else { pending=true; mic.launch(Manifest.permission.RECORD_AUDIO) }
    }
    fun apply() {
        client?.sendSettings(JSONObject().put("pitch_shift",pitch.toDouble()).put("formant_shift",formant.toDouble())
            .put("f0_method",f0).put("index_rate",index.toDouble()).put("filter_radius",filter.toInt())
            .put("rms_mix_rate",rms.toDouble()).put("protect",protect.toDouble()).put("bypass",bypass)
            .put("silence_saver",saver).put("silence_threshold_db",silence.toDouble())
            .put("effects",JSONObject().put("noise_gate",gate).put("reverb",reverb).put("echo",echo).put("robot",robot).put("compressor",compressor)))
        status=if(client!=null) "Settings sent" else "Saved locally • connect to apply"
    }

    MaterialTheme(colorScheme=darkColorScheme(primary=CYAN,secondary=MINT,background=BG,surface=Color(0xFF0B202B),onPrimary=BG)) {
        Scaffold(containerColor=BG,bottomBar={
            NavigationBar(containerColor=Color(0xFF091B25)) {
                listOf("Home","Voice","Models","vCamera","Cloud VM","More").forEach { t ->
                    val ic=when(t){"Home"->Icons.Filled.Dashboard;"Voice"->Icons.Filled.GraphicEq;"Models"->Icons.Filled.RecordVoiceOver;"vCamera"->Icons.Filled.CameraAlt;"Cloud VM"->Icons.Filled.Cloud;else->Icons.Filled.Tune}
                    NavigationBarItem(selected=tab==t,onClick={tab=t},icon={Icon(ic,null)},label={Text(t)})
                }
            }
        }) { pad ->
            Column(Modifier.fillMaxSize().padding(pad)) {
                Row(Modifier.fillMaxWidth().background(Brush.horizontalGradient(listOf(Color(0xFF0D2937),BG))).padding(16.dp),verticalAlignment=Alignment.CenterVertically) {
                    Icon(Icons.Filled.GraphicEq,null,tint=CYAN,modifier=Modifier.size(34.dp))
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)){Text("ShadowOS",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold);Text("NATIVE VOICE CONTROL",style=MaterialTheme.typography.labelSmall,color=CYAN)}
                    Text(status.take(15),color=if(status.contains("connected",true)) MINT else MUTED,style=MaterialTheme.typography.labelSmall)
                }
                when(tab) {
                    "Home" -> HomeUI(activeModel,status,latency,{tab="Voice"},{tab="Models"},{tab="More";section="Effects"},{tab="More";section=it})
                    "Voice" -> VoiceUI(url,{url=it;prefs.edit().putString("server_url",it).apply()},status,activeModel,latency,level,pitch,{pitch=it},formant,{formant=it},f0,{f0=it},bypass,{bypass=it},::start,{client?.disconnect();client=null;status="Disconnected"},::apply,{tab="More";section="Settings"})
                    "Models" -> ModelsUI(activeModel,{openStudio(context,url)})
                    "vCamera" -> VirtualCameraScreen()
                    "Cloud VM" -> CloudVmScreen()
                    else -> MoreUI(section,{section=it},index,{index=it},filter,{filter=it},rms,{rms=it},protect,{protect=it},gate,{gate=it},reverb,{reverb=it},echo,{echo=it},robot,{robot=it},compressor,{compressor=it},saver,{saver=it},silence,{silence=it},rate,{rate=it},chunk,{chunk=it},picked,{picker.launch(arrayOf("audio/*"))},presets,preset,{preset=it},showSave,{showSave=it},presetName,{presetName=it},::apply,{if(presetName.isNotBlank()){presets=presets+presetName.trim();preset=presetName.trim();presetName="";showSave=false}},{openStudio(context,url)})
                }
            }
        }
    }
}

@Composable private fun HomeUI(model:String,status:String,latency:String,live:()->Unit,models:()->Unit,more:()->Unit,open:(String)->Unit) {
    LazyColumn(Modifier.fillMaxSize().padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item { Panel {
            Text("VOICE COMMAND CENTER",color=CYAN,style=MaterialTheme.typography.labelSmall)
            Text("Your voice.\nYour identity.",style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.Bold)
            Text("Native microphone streaming with AI voice conversion.",color=MUTED)
            Spacer(Modifier.height(12.dp))
            Button(live,Modifier.fillMaxWidth(),colors=ButtonDefaults.buttonColors(containerColor=CYAN,contentColor=BG)){Icon(Icons.Filled.Mic,null);Text("OPEN LIVE VOICE STUDIO")}
        } }
        item { Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){Metric("CONNECTION",status,Modifier.weight(1f));Metric("LATENCY",if(latency=="--") "--" else latency+" ms",Modifier.weight(1f))} }
        item { Panel { Section("ACTIVE VOICE MODEL","MANAGE",models);Text(model,fontWeight=FontWeight.Bold);Text("Server-reported active model",color=MUTED) } }
        item { Text("SHADOWOS MODULES",color=CYAN,fontWeight=FontWeight.Bold) }
        item { Column(verticalArrangement=Arrangement.spacedBy(8.dp)) {
            listOf("Effects","Presets","Converter","Recordings","Monitor","Settings").chunked(2).forEach { row ->
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)) { row.forEach { name ->
                    Panel(Modifier.weight(1f).clickable { open(name) }) { Icon(Icons.Filled.GraphicEq,null,tint=CYAN);Text(name,fontWeight=FontWeight.SemiBold);Text("Open module",color=MUTED,style=MaterialTheme.typography.labelSmall) }
                } }
            }
        } }
    }
}

@Composable private fun VoiceUI(url:String,onUrl:(String)->Unit,status:String,model:String,latency:String,level:Float,pitch:Float,onPitch:(Float)->Unit,formant:Float,onFormant:(Float)->Unit,f0:String,onF0:(String)->Unit,bypass:Boolean,onBypass:(Boolean)->Unit,start:()->Unit,stop:()->Unit,apply:()->Unit,settings:()->Unit) {
    LazyColumn(Modifier.fillMaxSize().padding(16.dp),verticalArrangement=Arrangement.spacedBy(12.dp)) {
        item { Heading("Live Voice Studio","REAL-TIME NATIVE AUDIO") }
        item { Panel { Section("BACKEND CONNECTION","SETTINGS",settings);OutlinedTextField(url,onUrl,Modifier.fillMaxWidth(),label={Text("Backend URL")},placeholder={Text("https://your-server.example.com")},singleLine=true);Text("Microphone → Native WebSocket → AI server → Speaker",color=MUTED) } }
        item { Panel {
            Row(verticalAlignment=Alignment.CenterVertically){Column(Modifier.weight(1f)){Text("LIVE ENGINE",color=CYAN);Text(status,fontWeight=FontWeight.Bold);Text(model,color=MUTED)};Column(horizontalAlignment=Alignment.End){Text(if(latency=="--") "--" else latency+" ms",color=MINT,style=MaterialTheme.typography.titleLarge);Text("LATENCY",color=MUTED)}}
            Spacer(Modifier.height(12.dp));Text("MICROPHONE INPUT",color=MUTED);LinearProgressIndicator(progress={level.coerceIn(0f,1f)},Modifier.fillMaxWidth().height(8.dp),color=MINT)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){Button(start,Modifier.weight(1f),colors=ButtonDefaults.buttonColors(containerColor=CYAN,contentColor=BG)){Text("START")};OutlinedButton(stop,Modifier.weight(1f)){Text("STOP")}}
        } }
        item { Panel {
            Section("VOICE TRANSFORM","APPLY",apply)
            SliderControl("Pitch shift",pitch,-12f,12f,onPitch,pitch.toInt().toString()+" st")
            SliderControl("Formant shift",formant,-6f,6f,onFormant,formant.toString())
            var expanded by remember{mutableStateOf(false)}
            Box { OutlinedButton({expanded=true}){Text("F0 method: "+f0);Icon(Icons.Filled.ArrowDropDown,null)};DropdownMenu(expanded,{expanded=false}){listOf("pm","harvest","crepe","rmvpe").forEach{DropdownMenuItem(text={Text(it.uppercase())},onClick={onF0(it);expanded=false})}} }
            Row(verticalAlignment=Alignment.CenterVertically){Text("Bypass conversion",Modifier.weight(1f));Switch(bypass,onBypass)}
            Button(apply,Modifier.fillMaxWidth()){Text("APPLY VOICE SETTINGS")}
        } }
    }
}

@Composable private fun ModelsUI(active:String,studio:()->Unit) {
    LazyColumn(Modifier.fillMaxSize().padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        item { Heading("Voice Models","MODEL LIBRARY") }
        item { Panel { Text("ACTIVE SERVER MODEL",color=CYAN);Text(active,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold);Text("Model inventory is supplied by the connected backend.",color=MUTED) } }
        items(listOf("Model Manager","Upload Checkpoint","Activate Model","Delete Model")){name->Panel(Modifier.clickable{studio()}){Row(verticalAlignment=Alignment.CenterVertically){Icon(Icons.Filled.RecordVoiceOver,null,tint=CYAN);Spacer(Modifier.width(10.dp));Text(name,Modifier.weight(1f));Icon(Icons.Filled.ChevronRight,null,tint=MUTED)}}}
        item { Button(studio,Modifier.fillMaxWidth()){Text("OPEN SERVER MODEL MANAGER")} }
    }
}

@Composable private fun MoreUI(section:String,setSection:(String)->Unit,index:Float,onIndex:(Float)->Unit,filter:Float,onFilter:(Float)->Unit,rms:Float,onRms:(Float)->Unit,protect:Float,onProtect:(Float)->Unit,gate:Boolean,onGate:(Boolean)->Unit,reverb:Boolean,onReverb:(Boolean)->Unit,echo:Boolean,onEcho:(Boolean)->Unit,robot:Boolean,onRobot:(Boolean)->Unit,compressor:Boolean,onCompressor:(Boolean)->Unit,saver:Boolean,onSaver:(Boolean)->Unit,silence:Float,onSilence:(Float)->Unit,rate:String,onRate:(String)->Unit,chunk:String,onChunk:(String)->Unit,audio:Uri?,pick:()->Unit,presets:List<String>,preset:String,onPreset:(String)->Unit,showSave:Boolean,onShowSave:(Boolean)->Unit,presetName:String,onPresetName:(String)->Unit,apply:()->Unit,save:()->Unit,studio:()->Unit) {
    val tabs=listOf("Effects","Presets","Converter","Recordings","Monitor","Settings","Runtime")
    LazyColumn(Modifier.fillMaxSize().padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)) {
        item { Heading("Control Modules","SHADOWOS WORKSPACE") }
        item { Column(verticalArrangement=Arrangement.spacedBy(4.dp)){tabs.chunked(4).forEach{row->Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){row.forEach{FilterChip(section==it,{setSection(it)},label={Text(it)})}}}} }
        when(section) {
            "Effects" -> {
                item { Panel { Section("DSP EFFECTS RACK","APPLY",apply);ToggleRow("Noise Gate",gate,onGate);ToggleRow("Reverb",reverb,onReverb);ToggleRow("Echo",echo,onEcho);ToggleRow("Robot",robot,onRobot);ToggleRow("Compressor",compressor,onCompressor) } }
                item { Panel { Section("RVC PARAMETERS","APPLY",apply);SliderControl("Index rate",index,0f,1f,onIndex,index.toString());SliderControl("Filter radius",filter,0f,7f,onFilter,filter.toInt().toString());SliderControl("RMS mix rate",rms,0f,1f,onRms,rms.toString());SliderControl("Protect",protect,0f,.5f,onProtect,protect.toString());Button(apply,Modifier.fillMaxWidth()){Text("APPLY EFFECTS")} } }
            }
            "Presets" -> {
                item { Panel { Section("VOICE PRESETS","SAVE CURRENT",{onShowSave(true)});presets.forEach{Row(Modifier.fillMaxWidth().clickable{onPreset(it)}.padding(8.dp)){Text(it,Modifier.weight(1f));if(preset==it)Text("ACTIVE",color=MINT)}} } }
                item { Button(apply,Modifier.fillMaxWidth()){Text("APPLY SELECTED PRESET")} }
            }
            "Converter" -> item { Panel { Section("AUDIO FILE CONVERTER","PICK AUDIO",pick);Text(audio?.lastPathSegment ?: "No file selected",color=MUTED);Button(pick,Modifier.fillMaxWidth()){Text("SELECT AUDIO FILE")};Text("File conversion and export are performed by the backend studio.",color=MUTED);OutlinedButton(studio,Modifier.fillMaxWidth()){Text("OPEN CONVERTER")} } }
            "Recordings" -> item { Panel { Section("RECORDING LIBRARY","OPEN STUDIO",studio);Text("Recorded takes, playback and WAV export are managed by the server studio.",color=MUTED);OutlinedButton(studio,Modifier.fillMaxWidth()){Text("OPEN RECORDING LIBRARY")} } }
            "Monitor" -> item { Panel { Section("AUDIO MONITOR","LIVE VOICE",{setSection("Effects")});Text("Input meter and server latency are available on the Live Voice screen.",color=MUTED);Text("Input • Output • Round trip • Model time • DSP time • Transport",color=CYAN) } }
            "Runtime" -> item { Panel { Section("RUNTIME & UPDATES","OPEN STUDIO",studio);Text("Runtime readiness, CPU/GPU providers, RVC setup, HuBERT/RMVPE and server updates are controlled by the backend.",color=MUTED);Button(studio,Modifier.fillMaxWidth()){Text("OPEN RUNTIME & UPDATE CENTER")} } }
            else -> item { Panel { Section("SERVER & STREAM SETTINGS","SAVE",apply);OutlinedTextField(rate,onRate,Modifier.fillMaxWidth(),label={Text("Sample rate (Hz)")},singleLine=true);OutlinedTextField(chunk,onChunk,Modifier.fillMaxWidth(),label={Text("Chunk size")},singleLine=true);ToggleRow("Silence Saver",saver,onSaver);SliderControl("Silence threshold",silence,-80f,-20f,onSilence,silence.toInt().toString()+" dB");Button(apply,Modifier.fillMaxWidth()){Text("SAVE STREAM SETTINGS")};Text("Set backend URL on Live Voice screen.",color=MUTED) } }
        }
    }
    if(showSave) AlertDialog(onDismissRequest={onShowSave(false)},title={Text("Save voice preset")},text={OutlinedTextField(presetName,onPresetName,label={Text("Preset name")})},confirmButton={TextButton(onClick=save){Text("SAVE")}},dismissButton={TextButton(onClick={onShowSave(false)}){Text("CANCEL")}},containerColor=Color(0xFF0B202B))
}

@Composable private fun Panel(modifier:Modifier=Modifier,content:@Composable ColumnScope.()->Unit){Surface(modifier.fillMaxWidth().border(1.dp,Color(0x4423C4F8),RoundedCornerShape(20.dp)),color=PANEL,shape=RoundedCornerShape(20.dp)){Column(Modifier.padding(15.dp),content=content)}}
@Composable private fun Heading(title:String,kicker:String){Column{Text(kicker,color=CYAN,style=MaterialTheme.typography.labelSmall,fontWeight=FontWeight.Bold);Text(title,style=MaterialTheme.typography.headlineSmall,fontWeight=FontWeight.Bold)}}
@Composable private fun Section(title:String,action:String?=null,onAction:()->Unit={}){Row(verticalAlignment=Alignment.CenterVertically){Text(title,modifier=Modifier.weight(1f),color=Color(0xFF9ADFF5),fontWeight=FontWeight.Bold);if(action!=null)TextButton(onAction){Text(action,color=CYAN)}}}
@Composable private fun Metric(label:String,value:String,modifier:Modifier=Modifier){Panel(modifier){Text(label,color=CYAN,style=MaterialTheme.typography.labelSmall);Text(value,fontWeight=FontWeight.Bold)}}
@Composable private fun ToggleRow(title:String,value:Boolean,onChange:(Boolean)->Unit){Row(Modifier.fillMaxWidth().padding(vertical=4.dp),verticalAlignment=Alignment.CenterVertically){Text(title,Modifier.weight(1f));Switch(value,onChange)}}
@Composable private fun SliderControl(label:String,value:Float,min:Float,max:Float,onChange:(Float)->Unit,readout:String){Column{Row{Text(label,Modifier.weight(1f));Text(readout,color=CYAN,style=MaterialTheme.typography.labelSmall)};Slider(value.coerceIn(min,max),onChange,valueRange=min..max,colors=SliderDefaults.colors(thumbColor=CYAN,activeTrackColor=CYAN))}}
private fun openStudio(context:Context,url:String){if(url.isNotBlank())runCatching{context.startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url.trim().trimEnd('/'))))}}
private fun connectNative(context:Context,url:String,rate:Int,chunk:Int,onClient:(NativeRealtimeVoiceClient)->Unit,onState:(String)->Unit,onError:(String)->Unit,onModel:(String)->Unit,onLatency:(String)->Unit,onLevel:(Float)->Unit){
    val base=url.trim().trimEnd('/')
    if(!base.startsWith("https://")&&!base.startsWith("http://")){onError("Enter a valid http:// or https:// URL");return}
    val c=NativeRealtimeVoiceClient(base,sampleRate=rate,chunkSize=chunk,listener=object:NativeRealtimeVoiceClient.Listener{
        override fun onState(state:String){(context as? ComponentActivity)?.runOnUiThread{onState(state.replaceFirstChar{it.uppercase()})}}
        override fun onError(message:String,cause:Throwable?){(context as? ComponentActivity)?.runOnUiThread{onError(message)}}
        override fun onServerStatus(status:JSONObject){(context as? ComponentActivity)?.runOnUiThread{onModel(status.optString("active_model","No model selected"))}}
        override fun onLatency(serverMs:Float){(context as? ComponentActivity)?.runOnUiThread{onLatency(serverMs.toInt().toString())}}
        override fun onInputLevel(rms:Float){(context as? ComponentActivity)?.runOnUiThread{onLevel((rms*4f).coerceIn(0f,1f))}}
    })
    onClient(c);c.connect()
}
