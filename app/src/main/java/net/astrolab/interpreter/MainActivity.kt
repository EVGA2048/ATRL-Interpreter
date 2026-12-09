package net.astrolab.interpreter

import android.Manifest
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Bundle
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.enableEdgeToEdge
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import kotlin.math.roundToInt
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.CancellationException
import androidx.compose.animation.expandVertically
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.*
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle

import androidx.compose.ui.draw.rotate
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.sqrt
import com.k2fsa.sherpa.onnx.Vad
import com.k2fsa.sherpa.onnx.VadModelConfig
import com.k2fsa.sherpa.onnx.SileroVadModelConfig

private val cobalt = Color(0xFF2859CC)
private val graphite = Color(0xFF252A32)
private val corner = RoundedCornerShape(12.dp)

class MainActivity : ComponentActivity() {
    private lateinit var engine: Engine
    private lateinit var archive: Archive
    private lateinit var settings: ApiSettings
    private var api by mutableStateOf(ApiConfig())
    private var cloud by mutableStateOf(true)
    private val photoWorker=Executors.newSingleThreadExecutor()
    private val photoVisionWorker=java.util.concurrent.ThreadPoolExecutor(1,1,0L,java.util.concurrent.TimeUnit.MILLISECONDS,
        java.util.concurrent.ArrayBlockingQueue<Runnable>(2))
    private val photoOcr by lazy{PhotoOcr(applicationContext)}
    private val photoAttachments by lazy{PhotoAttachments(applicationContext)}
    private val regionTranslator by lazy{RegionTranslator(photoOcr,engine)}
    private var photoViewer by mutableStateOf<String?>(null)
    private fun visionAvailable(config:ApiConfig)=supportsDeepSeekBalance(config.endpoint)&&config.model in setOf("deepseek-flash","deepseek-v4-flash","deepseek-v4-flash-vision-exp")
    private var photoDialog by mutableStateOf(false)
    private var photoBusy by mutableStateOf(false)
    private var photoError by mutableStateOf("")
    private var photoBitmap by mutableStateOf<android.graphics.Bitmap?>(null)
    private var photoTranslatedBitmap by mutableStateOf<android.graphics.Bitmap?>(null)
    private var photoShowTranslation by mutableStateOf(true)
    private var photoSaved by mutableStateOf(false)
    private var photoLanguage by mutableStateOf("auto")
    private var photoTarget by mutableStateOf("zh")
    private var photoSessionId:Long?=null
    private var cameraGranted by mutableStateOf(false)
    private var galleryMessage by mutableStateOf("")
    private var galleryBusy by mutableStateOf(false)
    private var galleryRevision by mutableIntStateOf(0)
    private var requestedGalleryRead=false
    private val galleryReadPermission=registerForActivityResult(ActivityResultContracts.RequestPermission()){
        galleryRevision++;openGalleryPicker()
    }
    private var pendingGallery:android.graphics.Bitmap?=null
    private val cameraPermission=registerForActivityResult(ActivityResultContracts.RequestPermission()){ok->
        cameraGranted=ok
        if(!ok)photoError="请允许相机访问。"
    }
    private val storagePermission=registerForActivityResult(ActivityResultContracts.RequestPermission()){ok->
        val image=pendingGallery;pendingGallery=null
        if(ok&&image!=null)saveGallery(image) else galleryMessage="未获得相册访问权限。"
    }
    private val pickPhoto=registerForActivityResult(ActivityResultContracts.GetContent()){uri->
        if(uri!=null&&!photoBusy){
            photoBusy=true;photoError=""
            photoWorker.execute{
                val result=runCatching{photoOcr.decode(uri,3000)}
                runOnUiThread{
                    photoBusy=false
                    result.onSuccess{capturePhoto(it)}.onFailure{photoError="无法读取照片。"}
                }
            }
        }
    }

    private var balance by mutableStateOf<AccountBalance?>(null)
    private var balanceThresholds by mutableStateOf(BalanceThresholds())
    private var balanceThresholdDialog by mutableStateOf(false)
    private var balanceError by mutableStateOf("")
    private var balanceLoading by mutableStateOf(false)
    private var balanceTime by mutableStateOf<Long?>(null)
    private var balanceRefresh by mutableIntStateOf(0)
    private var balanceDialog by mutableStateOf(false)
    private val balanceSupported get()=supportsDeepSeekBalance(api.endpoint)
    private val canQueryBalance get()=balanceSupported&&api.key.isNotBlank()&&cloud&&networkConnected

    private var networkConnected by mutableStateOf(false)
    private var connectivityManager:android.net.ConnectivityManager?=null
    private var connectivityCallback:android.net.ConnectivityManager.NetworkCallback?=null
    private var page by mutableStateOf("text")
    private var message by mutableStateOf("")
    private var draft by mutableStateOf("")
    private var direction by mutableStateOf("Russian")
    private var textResult by mutableStateOf<Segment?>(null)
    private var textBusy by mutableStateOf(false)
    private var terms by mutableStateOf(listOf<Term>())
    private var sessions by mutableStateOf(listOf<Session>())
    private var current by mutableStateOf<Session?>(null)
    private var viewed by mutableStateOf<Long?>(null)
    private var meterHistory by mutableStateOf(List(12){0f})
    private var recording by mutableStateOf(false)
    private var finishing by mutableStateOf(false)
    private var pending by mutableIntStateOf(0)
    private var partial by mutableStateOf<Recognition?>(null)
    private var russianStreaming by mutableStateOf(false)
    private var mixedRecognition by mutableStateOf(false)
    private var chineseRecognition by mutableStateOf(false)
    private var invertedTranslation by mutableStateOf(false)
    private var nativeLanguage by mutableStateOf("zh")
    private var partnerLanguage by mutableStateOf("ru")
    private var quickDraft by mutableStateOf("")
    private var quickOnlySession:Long?=null
    private var pausedSession by mutableStateOf<Long?>(null)
    private var pauseRequested=false
    private var captureAccumulated by mutableLongStateOf(0L)
    private val streamingWorker=Executors.newSingleThreadExecutor()
    private val editWorker=Executors.newFixedThreadPool(2)
    private data class SentenceEdit(val session:Long,val index:Int,val source:Boolean,val before:String,val selection:TextRange)
    private var sentenceEdit by mutableStateOf<SentenceEdit?>(null)
    private var partialGeneration=-1
    private var captureWarning by mutableStateOf("")
    private val localTranslation=Executors.newSingleThreadExecutor()
    private var captureStatus by mutableStateOf("就绪")
    private var modelStatus by mutableStateOf("")
    private var downloading by mutableStateOf(false)
    private var autoSpeak by mutableStateOf(false)
    private var tts: TextToSpeech? = null
    private val localSpeech by lazy{LocalSpeech(applicationContext)}
    private var ttsReady by mutableStateOf(false)
    private var ttsNotice by mutableStateOf("")
    private var summaryBusy by mutableStateOf<Long?>(null)
    private var summaryErrors by mutableStateOf<Map<Long,String>>(emptyMap())
    private val active = AtomicBoolean(false)
    private val asrJobs = AtomicInteger(0)
    private val soundDetector by lazy { SoundDetector(assets) }
    private val recognition = Executors.newSingleThreadExecutor()
    private val network = Executors.newSingleThreadExecutor()
    private val liveNetwork = Executors.newFixedThreadPool(3)
    private val russianNetwork = Executors.newSingleThreadExecutor()
    private var finalizer: (() -> Unit)? = null
    private val playbackOrder=OrderedCompletion()
    private val warming = AtomicBoolean(false)
    private val modelDownload = Executors.newSingleThreadExecutor()
    private val permission = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) startCapture() else captureStatus = "请允许麦克风权限"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(statusBarStyle=SystemBarStyle.auto(0xFFFFFFFF.toInt(),0xFF101113.toInt()),navigationBarStyle=SystemBarStyle.auto(0xFFFFFFFF.toInt(),0xFF1D1E21.toInt()))
        photoAttachments.cleanStaging()
        engine = Engine(applicationContext)
        observeConnectivity()
        archive = Archive(this); settings = ApiSettings(this)
        balanceThresholds=runCatching{settings.loadBalanceThresholds()}.getOrDefault(BalanceThresholds())
        runCatching{remotePairStore.load()}.onSuccess{saved->
            saved?.let{remotePair=it.first;remoteHost=it.second;remoteConnectionStatus="已保存配对"}
        }.onFailure{remoteConnectionStatus="配对凭据读取失败，请重新配对";runCatching{remotePairStore.forget()}}
        runCatching { settings.load() }.onSuccess { api = it }.onFailure { message = "API 配置读取失败，请重新保存" }
        nativeLanguage=archive.nativeLanguage();partnerLanguage=archive.partnerLanguage()
        if(partnerLanguage==nativeLanguage)partnerLanguage=if(nativeLanguage=="ru")"zh" else "ru"
        terms = archive.terms(); sessions = archive.sessions(); cloud = archive.cloudEnabled(); engine.setCloudAllowed(cloud)
        warmRecognition()
        tts = TextToSpeech(this) { status ->
            runOnUiThread{
                ttsReady=status==TextToSpeech.SUCCESS
                if(ttsReady){
                    tts?.setAudioAttributes(android.media.AudioAttributes.Builder().setUsage(android.media.AudioAttributes.USAGE_MEDIA).setContentType(android.media.AudioAttributes.CONTENT_TYPE_SPEECH).build())
                    tts?.setOnUtteranceProgressListener(object:android.speech.tts.UtteranceProgressListener(){
                        override fun onStart(id:String){android.util.Log.d("InterpreterTTS","started")}
                        override fun onDone(id:String){android.util.Log.d("InterpreterTTS","completed")}
                        override fun onError(id:String){runOnUiThread{autoSpeak=false;ttsNotice="朗读失败，请检查语音引擎。"}}
                    })
                }
            }
        }
        setContent {
            val dark = isSystemInDarkTheme()
            val scheme = if(dark) darkColorScheme(primary=Color(0xFF9BB5FF),background=Color(0xFF101113),surface=Color(0xFF1D1E21),surfaceVariant=Color(0xFF2C2D31),onSurface=Color(0xFFF4F4F5),onSurfaceVariant=Color(0xFFADB0B7),outline=Color(0xFF414349))
                else lightColorScheme(primary=cobalt,background=Color.White,surface=Color.White,surfaceVariant=Color(0xFFF3F5F8),onSurface=graphite,onBackground=graphite,onSurfaceVariant=Color(0xFF69717D),outline=Color(0xFFD7D7DB),secondary=cobalt)
            val defaults=Typography()
            fun sized(style:TextStyle,size:Int,height:Int,weight:FontWeight=FontWeight.Normal)=style.copy(
                fontSize=size.sp,lineHeight=height.sp,fontWeight=weight,letterSpacing=0.sp,
                platformStyle=androidx.compose.ui.text.PlatformTextStyle(includeFontPadding=false))
            val type=defaults.copy(
                titleLarge=sized(defaults.titleLarge,21,28,FontWeight.Medium),
                titleMedium=sized(defaults.titleMedium,17,24,FontWeight.Medium),
                titleSmall=sized(defaults.titleSmall,15,21,FontWeight.Medium),
                bodyLarge=sized(defaults.bodyLarge,16,24),
                bodyMedium=sized(defaults.bodyMedium,14,21),
                bodySmall=sized(defaults.bodySmall,12,17),
                labelLarge=sized(defaults.labelLarge,14,20,FontWeight.Medium),
                labelMedium=sized(defaults.labelMedium,12,17),
                labelSmall=sized(defaults.labelSmall,11,15))
            MaterialTheme(colorScheme=scheme,typography=type,shapes=Shapes(small=corner,medium=corner,large=corner)){
                Surface(Modifier.fillMaxSize(),color=scheme.background){
                    BalanceMonitor()
                    if(ttsNotice.isNotBlank())AlertDialog(onDismissRequest={ttsNotice=""},
                        title={Text("朗读")},
                        text={Text(ttsNotice)},
                        confirmButton={TextButton(onClick={ttsNotice="";openSpeechSettings()}){Text("语音设置")}},
                        dismissButton={TextButton(onClick={ttsNotice=""}){Text("关闭")}})

                    if(photoDialog)PhotoPage()
                    photoViewer?.let{key(it){PhotoViewer(it)}}
                    if(balanceDialog)BalanceDetails()
                    if(balanceThresholdDialog)BalanceThresholdDialog()
                    pendingPairChange?.let{PairChangeDialog(it)}
                    sentenceEdit?.let{request->key(request){SentenceEditDialog(request)}}
                    val parent=when(page){
                        "terms","detail"->"notes"
                        "remote"->"text"
                        "settings"->previousPage
                        else->null
                    }
                    BackHandler(parent!=null){parent?.let{navigate(it)}}
                    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding().imePadding()){
                        val wide=maxWidth>=650.dp
                        val compact=maxHeight<480.dp
                        var settledNetwork by remember{mutableStateOf<Boolean?>(null)}
                        var networkNotice by remember{mutableStateOf<String?>(null)}
                        LaunchedEffect(cloud,networkConnected){
                            if(!cloud){settledNetwork=null;networkNotice=null}
                            else{
                                delay(1200)
                                val previous=settledNetwork
                                settledNetwork=networkConnected
                                networkTransitionNotice(previous,networkConnected)?.let{networkNotice=it}
                            }
                        }
                        LaunchedEffect(networkNotice){
                            if(networkNotice!=null){delay(3400);networkNotice=null}
                        }
                        Column(Modifier.align(Alignment.TopCenter).widthIn(max=920.dp).fillMaxSize()){
                            val inset=if(wide)32.dp else 20.dp
                            val keyboardVisible=WindowInsets.ime.getBottom(LocalDensity.current)>0
                            val title=when(page){
                                "live"->"对话"; "text"->"翻译"; "assistant"->"助手"; "notes"->"资料库"
                                "terms"->"词库"; "remote"->"远程输入"; "settings"->"设置"; else->"会话"
                            }
                            Row(Modifier.fillMaxWidth().padding(start=if(parent==null)inset else 6.dp,end=10.dp,
                                top=if(compact)0.dp else 7.dp,bottom=if(compact)0.dp else 5.dp),verticalAlignment=Alignment.CenterVertically){
                                if(parent!=null)IconButton(onClick={navigate(parent)}){NavGlyph("back",scheme.primary,Modifier.size(24.dp).semantics{contentDescription="返回"})}
                                Text(title,fontSize=if(compact||parent!=null)20.sp else 25.sp,letterSpacing=0.sp,
                                    fontWeight=FontWeight.Medium,lineHeight=(if(compact||parent!=null)26 else 32).sp,maxLines=1,modifier=Modifier.weight(1f),
                                    style=LocalTextStyle.current.copy(platformStyle=androidx.compose.ui.text.PlatformTextStyle(includeFontPadding=false)))
                                if(page=="live")TranslationFlipToggle()
                                if(cloud&&balanceSupported&&api.key.isNotBlank()&&balanceError.isBlank()&&lowApiBalance(balance,balanceThresholds)&&parent==null)BalanceWarningIcon()
                                if(page in listOf("text","live","remote"))ModeIndicator()
                                if(page=="assistant"){
                                    IconButton(onClick={loadAssistant();assistantHistoryDialog=true},modifier=Modifier.size(44.dp)){NavGlyph("chat_history",scheme.onSurfaceVariant,Modifier.size(22.dp).semantics{contentDescription="历史对话"})}
                                    IconButton(onClick={startAssistantThread()},modifier=Modifier.size(44.dp)){NavGlyph("new_chat",scheme.onSurfaceVariant,Modifier.size(22.dp).semantics{contentDescription="新建对话"})}
                                    IconButton(onClick={assistantOptions=true},modifier=Modifier.size(44.dp)){NavGlyph("more",scheme.onSurfaceVariant,Modifier.size(22.dp).semantics{contentDescription="助手选项"})}
                                }
                                if(parent==null&&page!="assistant")IconButton(onClick={previousPage=page;navigate("settings")},modifier=Modifier.size(44.dp)){NavGlyph("settings",scheme.onSurfaceVariant,Modifier.size(22.dp))}
                            }
                            val pageStates=rememberSaveableStateHolder()
                            val displayedPage=page
                            key(displayedPage){
                                val primaryTab=displayedPage in listOf("text","live","assistant","notes")
                                val enter=remember{Animatable(if(primaryTab).72f else 0f)}
                                LaunchedEffect(Unit){enter.animateTo(1f,tween(if(primaryTab)160 else 210,easing=LinearOutSlowInEasing))}
                                Box(Modifier.weight(1f).fillMaxWidth().graphicsLayer{
                                    alpha=enter.value
                                    translationY=if(primaryTab)0f else (1-enter.value)*9.dp.toPx()
                                }.padding(horizontal=inset)){
                                    pageStates.SaveableStateProvider(displayedPage){
                                    when(displayedPage){
                                        "live"->LivePage(compact)
                                        "assistant"->AssistantPage()
                                        else->Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(bottom=20.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                                            if(message.isNotBlank())Text(message,color=scheme.primary,fontSize=13.sp)
                                            when(page){
                                                "text"->TextPage()
                                                "notes"->NotesPage()
                                                "terms"->TermsPage()
                                                "detail"->DetailPage()
                                                "settings"->SettingsPage()
                                                "remote"->RemoteInputPage()
                                            }
                                        }
                                    }
                                    }
                                }
                            }
                            if(page!="live"&&(recording||finishing||pausedSession!=null)){
                                Row(Modifier.fillMaxWidth().background(scheme.surfaceVariant).clickable{navigate("live")}.padding(start=inset,end=10.dp),
                                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                                    NavGlyph("live",scheme.primary,Modifier.size(22.dp))
                                    Text(if(finishing)"正在处理" else if(recording)"对话中" else "对话已暂停",modifier=Modifier.weight(1f),fontSize=15.sp)
                                    CaptureTime()
                                    IconButton(onClick={if(recording)pauseCapture() else {navigate("live");if(pending==0){if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)startCapture() else permission.launch(Manifest.permission.RECORD_AUDIO)}}},enabled=!finishing&&(recording||pending==0)){
                                        NavGlyph(if(recording)"pause" else "play",scheme.primary,Modifier.size(25.dp).semantics{contentDescription=if(recording)"暂停对话" else "继续对话"})
                                    }
                                }
                            }
                            if(!keyboardVisible&&page !in listOf("settings","detail")){
                                HorizontalDivider(color=scheme.outline.copy(alpha=.42f),thickness=.5.dp)
                                Row(Modifier.fillMaxWidth().background(scheme.background).padding(horizontal=6.dp,vertical=3.dp)){
                                    for((id,label) in listOf("text" to "翻译","live" to "对话","assistant" to "助手","notes" to "资料库")){
                                        val activeTab=page==id||parent==id
                                        BottomTab(id,label,activeTab,compact,Modifier.weight(1f)){if(page!=id)navigate(id)}
                                    }
                                }
                            }
                        }
                        AnimatedVisibility(visible=networkNotice!=null,
                            modifier=Modifier.align(Alignment.BottomCenter).padding(start=16.dp,end=16.dp,bottom=if(page in listOf("settings","detail"))14.dp else 76.dp),
                            enter=fadeIn(tween(160)),exit=fadeOut(tween(180))){
                            Surface(shape=RoundedCornerShape(12.dp),color=scheme.onSurface,
                                shadowElevation=4.dp){
                                Row(Modifier.padding(horizontal=15.dp,vertical=10.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                    Text(if(settledNetwork==true)"✓" else "!",fontSize=16.sp,fontWeight=FontWeight.Bold,
                                        color=if(settledNetwork==true)scheme.surface else if(dark)Color(0xFFB85C08) else Color(0xFFFFB568))
                                    Text(networkNotice.orEmpty(),fontSize=13.sp,color=scheme.surface)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    private fun observeConnectivity(){
        networkConnected=engine.hasInternetConnection()
        val cm=getSystemService(android.content.Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
        val cb=object:android.net.ConnectivityManager.NetworkCallback(){
            private fun refresh(){runOnUiThread{
                if(!isDestroyed)networkConnected=engine.hasInternetConnection()
            }}
            override fun onAvailable(network:android.net.Network)=refresh()
            override fun onLost(network:android.net.Network)=refresh()
            override fun onCapabilitiesChanged(network:android.net.Network,capabilities:android.net.NetworkCapabilities)=refresh()
        }
        runCatching{cm.registerDefaultNetworkCallback(cb)}.onSuccess{
            connectivityManager=cm;connectivityCallback=cb
        }
    }
    override fun onResume(){
        galleryRevision++

        super.onResume()
        if(::engine.isInitialized)networkConnected=engine.hasInternetConnection()
    }
    private fun summaryBlocker()=summaryAvailability(cloud,api.key.isNotBlank(),networkConnected)
    private fun changeMode(online:Boolean){
        if(!online)cancelPrivateAssistant()
        if(cloud==online)return
        cloud=online;archive.setCloud(online);engine.setCloudAllowed(online)
        if(!online)tts?.stop()
    }
    @Composable private fun TranslationFlipToggle(){
        val scheme=MaterialTheme.colorScheme
        val color by animateColorAsState(if(invertedTranslation)scheme.primary else scheme.onSurfaceVariant,tween(180),label="flip ink")
        val interaction=remember{MutableInteractionSource()}
        val pressed by interaction.collectIsPressedAsState()
        val scale by animateFloatAsState(if(pressed).86f else 1f,tween(if(pressed)80 else 160),label="flip press")
        var turns by remember{mutableIntStateOf(0)}
        val rotation by animateFloatAsState(turns*180f,tween(320,easing=FastOutSlowInEasing),label="flip rotation")
        IconToggleButton(checked=invertedTranslation,onCheckedChange={invertedTranslation=it;turns++},
            modifier=Modifier.size(44.dp).semantics{contentDescription="面对面显示"},interactionSource=interaction){
            NavGlyph("face_flip",color,Modifier.size(22.dp).graphicsLayer{rotationZ=rotation;scaleX=scale;scaleY=scale})
        }
    }
    @Composable private fun BalanceMonitor(){
        val config=api
        val allowed=canQueryBalance&&assistantForeground
        LaunchedEffect(config){balance=null;balanceError="";balanceTime=null;balanceLoading=false;balanceDialog=false}
        LaunchedEffect(config,allowed,balanceRefresh){
            if(!allowed)return@LaunchedEffect
            while(true){
                balanceLoading=true
                try{
                    val result=withContext(Dispatchers.IO){engine.accountBalance(config)}
                    if(api==config&&canQueryBalance&&assistantForeground){
                        balance=result;balanceTime=System.currentTimeMillis();balanceError=""
                    }
                }catch(e:CancellationException){throw e}
                catch(_:Exception){
                    if(api==config&&canQueryBalance){balanceError="无法查询余额"}
                }finally{if(api==config)balanceLoading=false}
                delay(120_000L)
            }
        }
    }
    @Composable private fun BalanceThresholdDialog(){
        var cny by remember{mutableStateOf(balanceThresholds.cny)}
        var usd by remember{mutableStateOf(balanceThresholds.usd)}
        var error by remember{mutableStateOf("")}
        val validCny=normalizeBalanceThreshold(cny)
        val validUsd=normalizeBalanceThreshold(usd)
        AlertDialog(onDismissRequest={balanceThresholdDialog=false},title={Text("低余额提醒阈值")},text={
            Column(verticalArrangement=Arrangement.spacedBy(12.dp)){
                Text("可用总余额低于对应币种的阈值时，在主页面顶部显示提醒。账户不可用时也会提示。",fontSize=14.sp,lineHeight=21.sp)
                OutlinedTextField(cny,{cny=it.take(11);error=""},label={Text("人民币 (CNY)")},singleLine=true,
                    isError=validCny==null,keyboardOptions=KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Decimal))
                OutlinedTextField(usd,{usd=it.take(11);error=""},label={Text("美元 (USD)")},singleLine=true,
                    isError=validUsd==null,keyboardOptions=KeyboardOptions(keyboardType=androidx.compose.ui.text.input.KeyboardType.Decimal))
                Text("请输入 0–1000000，最多两位小数。设置为 0 可关闭该币种的低余额阈值提醒。",fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                if(error.isNotBlank())Text(error,fontSize=12.sp,color=MaterialTheme.colorScheme.error)
            }
        },confirmButton={TextButton(enabled=validCny!=null&&validUsd!=null,onClick={
            val next=BalanceThresholds(validCny!!,validUsd!!)
            runCatching{settings.saveBalanceThresholds(next)}.onSuccess{
                balanceThresholds=next;balanceThresholdDialog=false
                if(!lowApiBalance(balance,next))balanceDialog=false
            }.onFailure{error="无法保存设置，请重试。"}
        }){Text("保存")}},dismissButton={TextButton(onClick={balanceThresholdDialog=false}){Text("取消")}})
    }
    @Composable private fun BalanceWarningIcon(){
        val orange=if(isSystemInDarkTheme())Color(0xFFFFB568) else Color(0xFFB85C08)
        IconButton(onClick={balanceDialog=true},modifier=Modifier.size(44.dp).semantics{contentDescription="API 余额较低"}){
            Canvas(Modifier.size(22.dp)){
                val w=size.width;val h=size.height;val st=1.7.dp.toPx()
                val line=Stroke(st,cap=StrokeCap.Round,join=androidx.compose.ui.graphics.StrokeJoin.Round)
                // Wallet with a partly visible card and a small exclamation on the right.
                val card=Path().apply{moveTo(w*.13f,h*.28f);lineTo(w*.69f,h*.08f);lineTo(w*.76f,h*.28f)}
                drawPath(card,orange,style=line)
                drawRoundRect(orange,topLeft=Offset(w*.10f,h*.27f),size=Size(w*.80f,h*.62f),
                    cornerRadius=androidx.compose.ui.geometry.CornerRadius(w*.10f),style=line)
                drawRoundRect(orange,topLeft=Offset(w*.55f,h*.45f),size=Size(w*.39f,h*.26f),
                    cornerRadius=androidx.compose.ui.geometry.CornerRadius(w*.06f),style=line)
                drawCircle(orange,w*.035f,center=Offset(w*.68f,h*.58f))
                drawLine(orange,Offset(w*.31f,h*.40f),Offset(w*.31f,h*.57f),st,StrokeCap.Round)
                drawCircle(orange,st*.50f,center=Offset(w*.31f,h*.70f))
            }
        }
    }
    @Composable private fun BalanceDetails(){
        AlertDialog(onDismissRequest={balanceDialog=false},
            title={Text(if(balance?.available==false)"API 账户不可用" else "API 余额较低")},
            text={Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                balance?.amounts?.forEach{item->
                    Text(displayBalance(item.currency,item.total),fontSize=24.sp,fontWeight=FontWeight.Medium)
                    balanceThresholds.forCurrency(item.currency)?.let{limit->
                        Text("提醒阈值 "+displayBalance(item.currency,limit),fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                Text("请及时充值，以免影响联网翻译及会话纪要。")
                balanceTime?.let{Text("上次更新 "+java.text.SimpleDateFormat("HH:mm",Locale.getDefault()).format(java.util.Date(it)),
                    fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)}
            }},
            confirmButton={TextButton(onClick={balanceDialog=false;previousPage=page;navigate("settings")}){Text("查看余额")}},
            dismissButton={TextButton(onClick={balanceDialog=false}){Text("关闭")}})
    }
    @Composable private fun NetworkModeButton(online:Boolean, description:String, onCamera:Boolean=false, unavailable:Boolean=false, onClick:()->Unit){
        val tint=when{
            unavailable -> if(onCamera || isSystemInDarkTheme()) Color(0xFFFFB568) else Color(0xFFB85C08)
            onCamera -> Color.White
            online -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
        val interaction=remember{MutableInteractionSource()}
        val pressed by interaction.collectIsPressedAsState()
        val scale by animateFloatAsState(if(pressed).88f else 1f,tween(if(pressed)80 else 160),label="network press")
        val ink by animateColorAsState(tint,tween(180),label="network ink")
        IconButton(onClick=onClick,modifier=Modifier.size(44.dp).semantics{contentDescription=description},interactionSource=interaction){
            NavGlyph(if(unavailable)"cloud_unavailable" else if(online)"cloud_mode" else "local_mode",ink,Modifier.size(22.dp).graphicsLayer{scaleX=scale;scaleY=scale})
        }
    }
    @Composable private fun ModeIndicator(){
        var expanded by remember{mutableStateOf(false)}
        val description=when{
            !cloud -> "纯本地模式，切换模式"
            !networkConnected -> "网络模式，当前无网络，切换模式"
            else -> "网络模式，切换模式"
        }
        Box{
            NetworkModeButton(cloud,description,unavailable=cloud&&!networkConnected){expanded=true}
            DropdownMenu(expanded=expanded,onDismissRequest={expanded=false}){
                DropdownMenuItem(text={Text("本地模式")},leadingIcon={NavGlyph("local_mode",MaterialTheme.colorScheme.onSurfaceVariant,Modifier.size(21.dp))},trailingIcon={if(!cloud)Text("✓",color=MaterialTheme.colorScheme.primary)},onClick={changeMode(false);expanded=false})
                DropdownMenuItem(text={Text(if(!networkConnected)"联网模式（无网络）" else "联网模式")},leadingIcon={NavGlyph(if(networkConnected)"cloud_mode" else "cloud_unavailable",MaterialTheme.colorScheme.onSurfaceVariant,Modifier.size(21.dp))},trailingIcon={if(cloud)Text("✓",color=MaterialTheme.colorScheme.primary)},onClick={changeMode(true);expanded=false})
            }
        }
    }
    private var previousPage="text"
    private fun navigate(to:String){
        if(page=="assistant"&&to!="assistant"){assistantOptions=false;assistantHistoryDialog=false;cancelPrivateAssistant()}
        page=to;message=""
        if(to=="live")warmRecognition()
    }
    private fun warmRecognition(){
        if(warming.compareAndSet(false,true)){
            recognition.execute{
                try{engine.prepareAsr()}catch(_:Exception){warming.set(false)}
            }
        }
    }
    @Composable private fun BottomTab(id:String,label:String,selectedTab:Boolean,compact:Boolean,modifier:Modifier=Modifier,onClick:()->Unit){
        val scheme=MaterialTheme.colorScheme
        val interaction=remember{MutableInteractionSource()}
        val pressed by interaction.collectIsPressedAsState()
        // The tab stays in place. Its contents compress together on touch, then settle
        // without overshoot; the selected state is a coordinated ink/optical-size change.
        val progress by animateFloatAsState(if(selectedTab)1f else 0f,
            tween(190,easing=FastOutSlowInEasing),label="tab selection")
        val pressScale by animateFloatAsState(if(pressed).91f else 1f,
            tween(if(pressed)85 else 170,easing=LinearOutSlowInEasing),label="tab press")
        val color=androidx.compose.ui.graphics.lerp(scheme.onSurfaceVariant,scheme.primary,progress)
        Box(modifier.heightIn(min=if(compact)44.dp else 53.dp)
            .semantics{selected=selectedTab;contentDescription=label}
            .clickable(interactionSource=interaction,indication=null,role=androidx.compose.ui.semantics.Role.Tab,onClick=onClick),
            contentAlignment=Alignment.Center){
            Column(Modifier.graphicsLayer{scaleX=pressScale;scaleY=pressScale},
                horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(2.dp,Alignment.CenterVertically)){
                TabGlyph(id,color,Modifier.size(24.dp).graphicsLayer{
                    val optical=.96f+.04f*progress
                    scaleX=optical;scaleY=optical
                })
                if(!compact)Text(label,color=color,fontSize=11.sp,lineHeight=14.sp,letterSpacing=.1.sp,fontWeight=FontWeight.Normal,
                    style=LocalTextStyle.current.copy(platformStyle=androidx.compose.ui.text.PlatformTextStyle(includeFontPadding=false)))
            }
        }
    }

    // A separate navigation icon family: one 24dp grid, consistent 1.7dp strokes and optical insets.
    // Selection changes ink only, rather than shape, fill or weight.
    @Composable private fun TabGlyph(id:String,color:Color,modifier:Modifier=Modifier){
        Canvas(modifier){
            val scale=size.width/24f
            val stroke=Stroke(1.7f*scale,cap=StrokeCap.Round,join=androidx.compose.ui.graphics.StrokeJoin.Round)
            fun line(x1:Float,y1:Float,x2:Float,y2:Float)=drawLine(color,Offset(x1*scale,y1*scale),Offset(x2*scale,y2*scale),stroke.width,StrokeCap.Round)
            fun outline(build:Path.()->Unit){
                val p=Path().apply(build)
                drawPath(p,color,style=stroke)
            }
            fun Path.m(x:Float,y:Float)=moveTo(x*scale,y*scale)
            fun Path.l(x:Float,y:Float)=lineTo(x*scale,y*scale)
            fun Path.q(x1:Float,y1:Float,x2:Float,y2:Float)=quadraticTo(x1*scale,y1*scale,x2*scale,y2*scale)
            when(id){
                "text"->{
                    // Two language characters on the same baseline; no overlapping boxes.
                    line(3f,6f,13f,6f);line(8f,3.5f,8f,6f)
                    outline{m(11f,6f);q(10f,13f,3f,16f)}
                    outline{m(5f,8.5f);q(7f,12.5f,11f,14f)}
                    outline{m(12f,20f);l(16.5f,9f);l(21f,20f)}
                    line(14.1f,15.8f,18.9f,15.8f)
                }
                "live"->{
                    // Opposed speech bubbles, read as conversation rather than a waveform.
                    outline{m(3f,4f);l(13f,4f);q(15f,4f,15f,6f);l(15f,11f);q(15f,13f,13f,13f);l(7f,13f);l(3f,16f);l(3f,4f)}
                    outline{m(18f,8f);l(19f,8f);q(21f,8f,21f,10f);l(21f,21f);l(17f,18f);l(11f,18f);q(9f,18f,9f,16f)}
                    line(6f,8f,12f,8f);line(6f,10.5f,10f,10.5f)
                }
                "assistant"->{
                    // Abstract four-point assistant mark and a small companion mark.
                    outline{m(10f,3f);q(11.3f,8.7f,17f,10f);q(11.3f,11.3f,10f,17f);q(8.7f,11.3f,3f,10f);q(8.7f,8.7f,10f,3f);close()}
                    outline{m(18.5f,13f);q(19.2f,16.3f,22f,17.5f);q(19.2f,18.7f,18.5f,22f);q(17.8f,18.7f,15f,17.5f);q(17.8f,16.3f,18.5f,13f);close()}
                }
                "notes"->{
                    // Library: aligned archival volumes rather than a generic history sheet.
                    outline{m(3.5f,4f);l(8f,4f);l(8f,20f);l(3.5f,20f);q(2.5f,20f,2.5f,19f);l(2.5f,5f);q(2.5f,4f,3.5f,4f);close()}
                    outline{m(8f,4f);l(12.5f,4f);q(13.5f,4f,13.5f,5f);l(13.5f,19f);q(13.5f,20f,12.5f,20f);l(8f,20f)}
                    outline{m(16f,4f);l(19.5f,3f);l(22f,18.5f);l(18.3f,19.3f);close()}
                    line(4.6f,8f,5.9f,8f);line(10f,8f,11.5f,8f)
                }
            }
        }
    }
    @Composable private fun NavGlyph(id:String,color:Color,modifier:Modifier=Modifier,active:Boolean=false){
        Canvas(if(id=="settings")modifier.semantics{contentDescription="设置"} else modifier){
            val w=size.width;val h=size.height;val st=if(id=="mic"&&w>30.dp.toPx())2.7.dp.toPx() else 1.8.dp.toPx()
            fun line(x1:Float,y1:Float,x2:Float,y2:Float)=drawLine(color,Offset(w*x1,h*y1),Offset(w*x2,h*y2),st,StrokeCap.Round)
            fun outline(p:Path)=drawPath(p,color,style=Stroke(st,cap=StrokeCap.Round,join=androidx.compose.ui.graphics.StrokeJoin.Round))
            fun path(points:List<Pair<Float,Float>>,close:Boolean=false)=Path().apply{
                moveTo(points[0].first*w,points[0].second*h);points.drop(1).forEach{lineTo(it.first*w,it.second*h)};if(close)close()
            }
            when(id){
                "cloud_mode","cloud_unavailable"->{
                    val warn=id=="cloud_unavailable"
                    val sx=if(warn).77f else 1f
                    fun x(v:Float)=w*v*sx
                    outline(Path().apply{
                        moveTo(x(.27f),h*.74f)
                        cubicTo(x(.03f),h*.74f,x(.03f),h*.40f,x(.26f),h*.38f)
                        cubicTo(x(.28f),h*.12f,x(.66f),h*.10f,x(.71f),h*.40f)
                        cubicTo(x(.99f),h*.34f,x(1.02f),h*.74f,x(.78f),h*.74f)
                        lineTo(x(.27f),h*.74f);close()
                    })
                    if(warn){line(.91f,.38f,.91f,.58f);drawCircle(color,w*.043f,Offset(w*.91f,h*.72f))}
                }
                "local_mode"->{
                    drawRoundRect(color,Offset(w*.21f,h*.21f),Size(w*.58f,h*.58f),
                        androidx.compose.ui.geometry.CornerRadius(w*.10f),style=Stroke(st))
                    drawRoundRect(color,Offset(w*.38f,h*.38f),Size(w*.24f,h*.24f),
                        androidx.compose.ui.geometry.CornerRadius(w*.035f),style=Stroke(st))
                    for(t in listOf(.36f,.64f)){
                        line(t,.08f,t,.21f);line(t,.79f,t,.92f)
                        line(.08f,t,.21f,t);line(.79f,t,.92f,t)
                    }
                }
                "face_flip"->{
                    // Outer-only circular arrows: one outer-facing barb per arc, no inner crossing.
                    // Both halves are the same path rotated 180 degrees.
                    val r=.32f
                    val end=330*Math.PI/180
                    val ex=.5f+r*kotlin.math.cos(end).toFloat()
                    val ey=.5f+r*kotlin.math.sin(end).toFloat()
                    for(turn in listOf(0f,180f)){
                        rotate(turn,Offset(w*.5f,h*.5f)){
                            drawArc(color,198f,132f,false,Offset(w*(.5f-r),h*(.5f-r)),
                                Size(w*r*2,h*r*2),style=Stroke(st,cap=StrokeCap.Round))
                            // Open arrow head on the outside of the circumference.
                            line(ex+.025f,ey-.19f,ex,ey)
                        }
                    }
                }
                "chat_history"->{
                    // Open history clock, with the returning arc ending at the arrow vertex.
                    outline(Path().apply{
                        arcTo(androidx.compose.ui.geometry.Rect(w*.125f,h*.125f,w*.875f,h*.875f),
                            180f,-315f,true)
                        lineTo(w*.125f,h*.333f)
                    })
                    outline(Path().apply{
                        moveTo(w*.125f,h*.125f)
                        lineTo(w*.125f,h*.333f)
                        lineTo(w*.333f,h*.333f)
                    })
                    outline(Path().apply{
                        moveTo(w*.5f,h*.292f)
                        lineTo(w*.5f,h*.5f)
                        lineTo(w*.667f,h*.583f)
                    })
                }
                "new_chat"->{
                    outline(Path().apply{moveTo(w*.55f,h*.14f);lineTo(w*.20f,h*.14f);quadraticTo(w*.11f,h*.14f,w*.11f,h*.23f);lineTo(w*.11f,h*.81f);quadraticTo(w*.11f,h*.89f,w*.20f,h*.89f);lineTo(w*.78f,h*.89f);quadraticTo(w*.87f,h*.89f,w*.87f,h*.80f);lineTo(w*.87f,h*.47f)})
                    line(.48f,.52f,.83f,.17f);line(.48f,.52f,.44f,.66f);line(.44f,.66f,.58f,.62f);line(.58f,.62f,.93f,.27f);line(.83f,.17f,.93f,.27f)
                }
                "more"->{for(x in listOf(.23f,.50f,.77f))drawCircle(color,w*.055f,Offset(w*x,h*.5f))}
                "up_send"->{line(.5f,.79f,.5f,.22f);line(.23f,.49f,.5f,.22f);line(.77f,.49f,.5f,.22f)}
                "check"->{line(.18f,.52f,.4f,.74f);line(.4f,.74f,.83f,.27f)}
                "back"->{line(.66f,.14f,.30f,.5f);line(.30f,.5f,.66f,.86f)}
                "down"->{line(.2f,.36f,.5f,.65f);line(.5f,.65f,.8f,.36f)}
                "swap"->{
                    line(.12f,.33f,.88f,.33f);line(.88f,.33f,.69f,.14f)
                    line(.88f,.67f,.12f,.67f);line(.12f,.67f,.31f,.86f)
                }
                "tune"->{
                    line(.10f,.30f,.24f,.30f);line(.5f,.30f,.90f,.30f)
                    line(.10f,.70f,.50f,.70f);line(.76f,.70f,.90f,.70f)
                    drawCircle(color,w*.13f,Offset(w*.37f,h*.30f),style=Stroke(st))
                    drawCircle(color,w*.13f,Offset(w*.63f,h*.70f),style=Stroke(st))
                }
                "expand"->{
                    line(.15f,.44f,.15f,.15f);line(.15f,.15f,.44f,.15f)
                    line(.85f,.56f,.85f,.85f);line(.85f,.85f,.56f,.85f)
                }
                "text"->{
                    val p=Path().apply{moveTo(w*.20f,h*.13f);lineTo(w*.68f,h*.13f);quadraticTo(w*.85f,h*.13f,w*.85f,h*.30f);lineTo(w*.85f,h*.57f);quadraticTo(w*.85f,h*.74f,w*.68f,h*.74f);lineTo(w*.43f,h*.74f);lineTo(w*.22f,h*.90f);lineTo(w*.25f,h*.74f);quadraticTo(w*.06f,h*.73f,w*.06f,h*.55f);lineTo(w*.06f,h*.30f);quadraticTo(w*.06f,h*.13f,w*.20f,h*.13f);close()}
                    if(active)drawPath(p,color.copy(alpha=.13f));outline(p)
                    line(.24f,.35f,.66f,.35f);line(.24f,.51f,.55f,.51f)
                }
                "live"->{for(i in 0..4){val x=.12f+i*.19f;val a=listOf(.14f,.30f,.43f,.26f,.12f)[i];drawLine(color,Offset(w*x,h*(.5f-a)),Offset(w*x,h*(.5f+a)),if(active)2.6.dp.toPx() else st,StrokeCap.Round)}}
                "assistant"->{
                    drawRoundRect(color,Offset(.08f*w,.11f*h),Size(.65f*w,.51f*h),androidx.compose.ui.geometry.CornerRadius(w*.13f),style=Stroke(st))
                    outline(path(listOf(.86f to .36f,.92f to .43f,.92f to .92f,.75f to .80f,.37f to .80f)))
                }
                "remote"->{
                    val corner=androidx.compose.ui.geometry.CornerRadius(w*.11f)
                    if(active)drawRoundRect(color.copy(alpha=.13f),Offset(w*.06f,h*.19f),Size(w*.88f,h*.62f),corner)
                    drawRoundRect(color,Offset(w*.06f,h*.19f),Size(w*.88f,h*.62f),corner,style=Stroke(st))
                    for(y in listOf(.37f,.52f))for(x in listOf(.23f,.41f,.59f,.77f))drawCircle(color,st*.57f,Offset(w*x,h*y))
                    line(.30f,.67f,.70f,.67f)
                }
                "computer"->{
                    drawRoundRect(color,Offset(w*.06f,h*.12f),Size(w*.88f,h*.60f),androidx.compose.ui.geometry.CornerRadius(w*.08f),style=Stroke(st))
                    line(.50f,.72f,.50f,.88f);line(.28f,.88f,.72f,.88f)
                }
                "send"->{outline(path(listOf(.08f to .12f,.93f to .50f,.08f to .88f,.24f to .50f),true));line(.24f,.50f,.93f,.50f)}
                "qr"->{
                    for((x,y) in listOf(.10f to .10f,.62f to .10f,.10f to .62f)){
                        drawRect(color,Offset(w*x,h*y),Size(w*.28f,h*.28f),style=Stroke(st))
                        drawRect(color,Offset(w*(x+.10f),h*(y+.10f)),Size(w*.08f,h*.08f))
                    }
                    line(.62f,.62f,.90f,.62f);line(.62f,.62f,.62f,.90f);line(.76f,.90f,.90f,.90f);line(.90f,.76f,.90f,.90f)
                }
                "notes"->{
                    val p=path(listOf(.20f to .08f,.66f to .08f,.84f to .27f,.84f to .92f,.20f to .92f),true)
                    if(active)drawPath(p,color.copy(alpha=.13f));outline(p);line(.66f,.08f,.66f,.27f);line(.66f,.27f,.84f,.27f)
                    for(i in 0..2)line(.34f,.43f+i*.15f,.69f,.43f+i*.15f)
                }
                "terms"->{
                    val p=Path().apply{moveTo(w*.50f,h*.23f);quadraticTo(w*.28f,h*.07f,w*.08f,h*.14f);lineTo(w*.08f,h*.80f);quadraticTo(w*.30f,h*.75f,w*.50f,h*.89f);quadraticTo(w*.70f,h*.75f,w*.92f,h*.80f);lineTo(w*.92f,h*.14f);quadraticTo(w*.72f,h*.07f,w*.50f,h*.23f);close()}
                    if(active)drawPath(p,color.copy(alpha=.13f));outline(p);line(.50f,.23f,.50f,.89f)
                }
                "camera"->{
                    val p=Path().apply{moveTo(w*.12f,h*.23f);lineTo(w*.32f,h*.23f);lineTo(w*.40f,h*.10f);lineTo(w*.65f,h*.10f);lineTo(w*.73f,h*.23f);lineTo(w*.88f,h*.23f);quadraticTo(w*.96f,h*.23f,w*.96f,h*.32f);lineTo(w*.96f,h*.83f);quadraticTo(w*.96f,h*.91f,w*.88f,h*.91f);lineTo(w*.12f,h*.91f);quadraticTo(w*.04f,h*.91f,w*.04f,h*.83f);lineTo(w*.04f,h*.32f);quadraticTo(w*.04f,h*.23f,w*.12f,h*.23f);close()}
                    outline(p);drawCircle(color,w*.22f,center=Offset(w*.50f,h*.57f),style=Stroke(st))
                }
                "mic"->{drawRoundRect(color,Offset(w*.35f,h*.06f),Size(w*.30f,h*.53f),androidx.compose.ui.geometry.CornerRadius(w*.15f),style=Stroke(st));drawArc(color,0f,180f,false,Offset(w*.20f,h*.25f),Size(w*.60f,h*.50f),style=Stroke(st,cap=StrokeCap.Round));line(.50f,.75f,.50f,.93f);line(.32f,.93f,.68f,.93f)}
                "copy"->{drawRoundRect(color,Offset(w*.30f,h*.26f),Size(w*.57f,h*.65f),androidx.compose.ui.geometry.CornerRadius(w*.09f),style=Stroke(st));line(.14f,.72f,.14f,.09f);line(.14f,.09f,.70f,.09f)}
                "speaker"->{outline(path(listOf(.10f to .37f,.30f to .37f,.52f to .15f,.52f to .85f,.30f to .63f,.10f to .63f),true));drawArc(color,-50f,100f,false,Offset(w*.37f,h*.24f),Size(w*.40f,h*.52f),style=Stroke(st,cap=StrokeCap.Round));drawArc(color,-49f,98f,false,Offset(w*.29f,h*.07f),Size(w*.65f,h*.86f),style=Stroke(st,cap=StrokeCap.Round))}
                "close"->{line(.27f,.27f,.73f,.73f);line(.73f,.27f,.27f,.73f)}
                "play"->{drawPath(path(listOf(.28f to .13f,.85f to .50f,.28f to .87f),true),color)}
                "pause"->{for(x in listOf(.24f,.58f))drawRoundRect(color,Offset(w*x,h*.15f),Size(w*.18f,h*.70f),androidx.compose.ui.geometry.CornerRadius(w*.035f))}
                "stop"->{drawRoundRect(color,Offset(w*.24f,h*.24f),Size(w*.52f,h*.52f),androidx.compose.ui.geometry.CornerRadius(w*.06f))}
                else->{drawCircle(color,w*.18f,style=Stroke(st));val p=Path().apply{for(i in 0..31){val a=i*Math.PI/16;val r=if(i%4==0||i%4==1).44 else .35;val x=w*(.5+r*kotlin.math.cos(a)).toFloat();val y=h*(.5+r*kotlin.math.sin(a)).toFloat();if(i==0)moveTo(x,y) else lineTo(x,y)};close()};outline(p)}
            }
        }
    }
    @Composable private fun Panel(content:@Composable ColumnScope.()->Unit){
        Surface(shape=RoundedCornerShape(16.dp),color=MaterialTheme.colorScheme.surface,modifier=Modifier.fillMaxWidth()){
            Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp),content=content)
        }
    }
    private fun languageName(code:String)=when(code){"zh"->"简体中文";"ru"->"俄语";"en"->"英语";"en+zh"->"中英混合";"ru+zh"->"中俄混合";"en+ru"->"俄英混合";"en+ru+zh"->"多语混合";else->"未识别"}
    @Composable private fun LanguageMenu(){
        var expanded by remember{mutableStateOf(false)}
        val detected=mixedCode(draft,engine.detectText(draft))
        val labels=mapOf("Chinese" to "简体中文","Russian" to "俄语","English" to "英语")
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
            Text(if(detected.isBlank())"检测语言" else languageName(detected),color=MaterialTheme.colorScheme.primary,fontSize=15.sp,fontWeight=FontWeight.Medium)
            Text("→",color=MaterialTheme.colorScheme.onSurfaceVariant,fontSize=18.sp)
            Box {
                TextButton(onClick={expanded=true}){Text(languageName(engine.targetFor(detected,direction))+" ▾",fontSize=15.sp)}
                DropdownMenu(expanded=expanded,onDismissRequest={expanded=false}){
                    labels.forEach{(id,label)->DropdownMenuItem(text={Text(label)},onClick={direction=id;textResult=null;expanded=false})}
                }
            }
        }
    }
    @Composable private fun TextPage(){
        val scheme=MaterialTheme.colorScheme
        val focus=LocalFocusManager.current
        val keyboard=LocalSoftwareKeyboardController.current
        Surface(color=scheme.background,modifier=Modifier.fillMaxWidth()){
            Column{
                LanguageMenu()
                HorizontalDivider(color=scheme.outline.copy(alpha=.55f))
                BasicTextField(value=draft,onValueChange={draft=it;textResult=null},modifier=Modifier.fillMaxWidth().padding(top=14.dp,bottom=8.dp).heightIn(min=120.dp),
                    textStyle=TextStyle(color=scheme.onSurface,fontSize=20.sp,lineHeight=29.sp),cursorBrush=SolidColor(scheme.primary),decorationBox={inner->
                    Box{if(draft.isEmpty())Text("输入文字",color=scheme.onSurfaceVariant.copy(alpha=.85f),fontSize=20.sp);inner()}
                })
                Row(Modifier.fillMaxWidth().padding(bottom=5.dp),verticalAlignment=Alignment.CenterVertically){
                    IconButton(onClick={draft="";textResult=null},enabled=draft.isNotEmpty()&&!textBusy){
                        NavGlyph("close",if(draft.isNotEmpty())scheme.onSurfaceVariant else scheme.onSurfaceVariant.copy(alpha=.35f),Modifier.size(22.dp).semantics{contentDescription="清除"})
                    }
                    IconButton(onClick={focus.clearFocus();keyboard?.hide();openPhoto()},enabled=!photoBusy){
                        NavGlyph("camera",scheme.primary,Modifier.size(23.dp).semantics{contentDescription="拍照翻译"})
                    }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick={focus.clearFocus();keyboard?.hide();translateTyped()},enabled=draft.isNotBlank()&&!textBusy,shape=RoundedCornerShape(12.dp),modifier=Modifier.height(44.dp),contentPadding=PaddingValues(horizontal=24.dp)){
                        if(textBusy){CircularProgressIndicator(Modifier.size(15.dp),strokeWidth=2.dp,color=scheme.primary);Spacer(Modifier.width(8.dp))}
                        if(!textBusy)NavGlyph("send",LocalContentColor.current,Modifier.size(19.dp))
                        Spacer(Modifier.width(7.dp));Text(if(textBusy)"翻译中" else "翻译",fontSize=15.sp)
                    }
                }
            }
        }
        HorizontalDivider(color=scheme.outline.copy(alpha=.55f))
        AnimatedVisibility(textResult!=null,enter=fadeIn(tween(200))+expandVertically(tween(220),expandFrom=Alignment.Top)){
            textResult?.let{s->
                Surface(shape=RoundedCornerShape(18.dp),color=scheme.surface,modifier=Modifier.fillMaxWidth()){
                    Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Text(languageName(s.target),color=scheme.primary,fontSize=14.sp,fontWeight=FontWeight.Medium,modifier=Modifier.weight(1f))
                            IconButton(onClick={speak(s.translated,s.target)},enabled=s.translated.isNotBlank()){NavGlyph("speaker",scheme.primary,Modifier.size(22.dp).semantics{contentDescription="朗读"})}
                            IconButton(onClick={copyText(s.translated)},enabled=s.translated.isNotBlank()){NavGlyph("copy",scheme.primary,Modifier.size(20.dp).semantics{contentDescription="复制"})}
                        }
                        SelectionContainer{Text(s.translated.ifBlank{if(s.error.isBlank())"正在翻译…" else "未获得译文"},fontSize=21.sp,lineHeight=30.sp,color=scheme.onSurface)}
                        if(s.error.isNotBlank())Text(s.error,fontSize=12.sp,color=scheme.onSurfaceVariant)
                        Spacer(Modifier.height(4.dp))
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().heightIn(min=56.dp).clickable{focus.clearFocus();keyboard?.hide();navigate("remote")},verticalAlignment=Alignment.CenterVertically){
            NavGlyph("computer",scheme.primary,Modifier.size(23.dp))
            Text("远程输入",fontSize=16.sp,modifier=Modifier.weight(1f).padding(start=14.dp))
            NavGlyph("back",scheme.onSurfaceVariant,Modifier.size(18.dp).rotate(180f))
        }
    }
    private var remotePair by mutableStateOf<InputPairing?>(null)
    private val remotePairStore by lazy{InputPairStore(applicationContext)}
    private var remoteScanner by mutableStateOf(false)
    private val remoteCameraPermission=registerForActivityResult(ActivityResultContracts.RequestPermission()){granted->
        remoteScanner=granted
        if(!granted)remoteConnectionStatus="相机权限未授予"
    }
    private var remoteHost by mutableStateOf("")
    private var remoteManual by mutableStateOf(false)
    private var remoteSource by mutableStateOf("")
    private var remoteTranslation by mutableStateOf("")
    private var remoteStatus by mutableStateOf("")
    private var remoteBusy by mutableStateOf(false)
    private val remoteWorker=Executors.newSingleThreadExecutor()
    private var remoteConnectionStatus by mutableStateOf("")
    private var remoteOperation by mutableStateOf("")
    private var remoteVerifiedAt=0L
    private fun startRemotePair(pair:InputPairing,host:String,manual:Boolean=false){
        if(remoteBusy)return
        remotePair=pair;remoteHost=host;remoteManual=manual
        remoteBusy=true;remoteOperation="pair";remoteConnectionStatus="正在配对…"
        remoteWorker.execute{
            val result=runCatching{
                val (candidate,address)=(if(manual)null else InputDiscovery.resolve(applicationContext,pair))?: (pair to host)
                // Retry alternative advertised addresses only if TCP never connected.
                // Once a TLS connection starts, do not replay a pairing request.
                val routes=if(manual)listOf(address) else (listOf(address)+candidate.hosts).distinct().take(4)
                var verified:InputPairing?=null
                var connectedHost=address
                var lastFailure:InputConnectionFailure?=null
                for(host in routes){
                    try{
                        verified=RemoteInputClient.pair(candidate,host)
                        connectedHost=host
                        break
                    }catch(e:InputConnectionFailure){
                        if(e.stage!=InputFailureStage.TCP)throw e
                        lastFailure=e
                    }
                }
                val authenticated=verified?:throw (lastFailure?:IllegalStateException("No route"))
                remotePairStore.save(authenticated,connectedHost)
                authenticated to connectedHost
            }
            runOnUiThread{
                remoteBusy=false;remoteOperation=""
                result.onSuccess{remotePair=it.first;remoteHost=it.second;remoteVerifiedAt=android.os.SystemClock.elapsedRealtime();remoteConnectionStatus="配对成功"}
                    .onFailure{remoteConnectionStatus=inputConnectionMessage(it)}
            }
        }
    }
    private fun scanRemote(){
        if(remoteBusy)return
        if(androidx.core.content.ContextCompat.checkSelfPermission(this,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)remoteScanner=true
        else remoteCameraPermission.launch(Manifest.permission.CAMERA)
    }
    private fun checkRemote(pair:InputPairing){
        if(remoteBusy)return
        val address=remoteHost;val manual=remoteManual
        remoteBusy=true;remoteOperation="check";remoteConnectionStatus="正在连接…"
        remoteWorker.execute{
            val result=runCatching{
                val (candidate,host)=(if(manual)null else InputDiscovery.resolve(applicationContext,pair))?: (pair to address)
                val status=RemoteInputClient.statusInfo(candidate,host)
                remotePairStore.save(status.pair,host)
                Triple(status.pair,host,status.armed)
            }
            runOnUiThread{
                remoteBusy=false;remoteOperation=""
                result.onSuccess{
                    remotePair=it.first;remoteHost=it.second;remoteVerifiedAt=android.os.SystemClock.elapsedRealtime()
                    remoteConnectionStatus=if(it.third)"已连接，输入已授权" else "已连接，输入未授权"
                }.onFailure{remoteConnectionStatus=inputConnectionMessage(it)}
            }
        }
    }
    @Composable private fun RemoteInputPage(){
        val scheme=MaterialTheme.colorScheme
        val focus=LocalFocusManager.current
        val keyboard=LocalSoftwareKeyboardController.current
        val pair=remotePair
        val paired=pair?.authenticated==true
        var menu by remember{mutableStateOf(false)}
        var details by remember{mutableStateOf(false)}
        var manual by remember{mutableStateOf(false)}
        var manualAddress by remember{mutableStateOf("")}
        var paste by remember{mutableStateOf(false)}
        var pairingText by remember{mutableStateOf("")}
        var forget by remember{mutableStateOf(false)}
        val pushReady=paired&&remoteTranslation.isNotBlank()&&!remoteBusy
        fun hideKeyboard(){focus.clearFocus();keyboard?.hide()}
        if(paste)AlertDialog(onDismissRequest={paste=false;pairingText=""},title={Text("输入配对信息")},
            text={OutlinedTextField(pairingText,{pairingText=it.take(4096)},label={Text("配对信息")},singleLine=true,
                visualTransformation=androidx.compose.ui.text.input.PasswordVisualTransformation())},
            confirmButton={TextButton(enabled=pairingText.isNotBlank(),onClick={
                runCatching{InputPairing.parse(pairingText)}.onSuccess{
                    paste=false;pairingText="";hideKeyboard();startRemotePair(it,it.hosts.first())
                }.onFailure{remoteConnectionStatus="配对信息无效";paste=false;pairingText=""}
            }){Text("配对")}},dismissButton={TextButton(onClick={paste=false;pairingText=""}){Text("取消")}})
        if(forget)AlertDialog(onDismissRequest={forget=false},title={Text("忘记这台电脑？")},
            text={Text("仅撤销本机配对凭据。重新连接须完成双端配对。")},
            confirmButton={TextButton(onClick={
                forget=false
                val cleared=runCatching{remotePairStore.forget()}.isSuccess
                if(cleared){remotePair=null;remoteHost="";remoteManual=false;remoteVerifiedAt=0;remoteConnectionStatus="已忘记配对"}
                else{remotePair=pair?.copy(authenticated=false);remoteConnectionStatus="配对凭据撤销失败"}
            }){Text("忘记")}},dismissButton={TextButton(onClick={forget=false}){Text("取消")}})
        if(manual&&pair!=null)AlertDialog(onDismissRequest={manual=false},title={Text("电脑地址")},
            text={OutlinedTextField(manualAddress,{manualAddress=it.take(64)},label={Text("IPv4:端口")},singleLine=true)},
            confirmButton={TextButton(onClick={
                val address=manualAddress.substringBeforeLast(':',"")
                val port=manualAddress.substringAfterLast(':',"").toIntOrNull()
                if(isPrivateInputHost(address)&&port!=null&&port in 1..65535){
                    val next=pair.copy(hosts=(listOf(address)+pair.hosts).distinct().take(16),port=port)
                    remotePair=next;remoteHost=address;remoteManual=true;remoteVerifiedAt=0;manual=false;remoteConnectionStatus="地址已更新"
                }else{remoteConnectionStatus="地址无效";manual=false}
            }){Text("确定")}},dismissButton={TextButton(onClick={manual=false}){Text("取消")}})
        if(remoteScanner)PairingScanner(this,onResult={
            remoteScanner=false;startRemotePair(it,it.hosts.first())
        },onClose={remoteScanner=false})
        Surface(shape=RoundedCornerShape(10.dp),color=scheme.surface,modifier=Modifier.fillMaxWidth()){
            Column(Modifier.padding(horizontal=16.dp,vertical=12.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
                Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                    NavGlyph("computer",scheme.primary,Modifier.size(30.dp))
                    Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                        Text(if(paired)pair?.deviceName.orEmpty().ifBlank{"已配对电脑"} else "设备连接",fontSize=18.sp,fontWeight=FontWeight.Medium)
                        Text(remoteConnectionStatus.ifBlank{when{paired->"已配对";pair!=null->"未完成配对";else->"未配对"}},fontSize=13.sp,color=scheme.onSurfaceVariant)
                    }
                    if(remoteOperation in listOf("pair","check"))CircularProgressIndicator(Modifier.size(20.dp),strokeWidth=2.dp)
                    Box{
                        IconButton(onClick={menu=true},enabled=!remoteBusy){
                            NavGlyph("settings",scheme.onSurfaceVariant,Modifier.size(21.dp).semantics{contentDescription="连接选项"})
                        }
                        DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                            if(pair==null){
                                DropdownMenuItem(text={Text("输入配对信息")},onClick={menu=false;paste=true})
                            }else{
                                if(paired)DropdownMenuItem(text={Text("检查连接")},onClick={menu=false;checkRemote(pair)})
                                pair.hosts.forEach{host->DropdownMenuItem(text={Text(host)},onClick={remoteHost=host;remoteManual=true;remoteVerifiedAt=0;menu=false;remoteConnectionStatus="地址已选择"})}
                                DropdownMenuItem(text={Text("手动指定地址")},onClick={manualAddress=remoteHost+":"+pair.port;manual=true;menu=false})
                                DropdownMenuItem(text={Text("忘记配对")},onClick={menu=false;forget=true})
                            }
                        }
                    }
                }
                if(pair!=null){
                    HorizontalDivider(color=scheme.outline.copy(alpha=.4f))
                    Row(Modifier.fillMaxWidth().clickable{details=!details}.padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                        Text("连接详情",fontSize=13.sp,color=scheme.onSurfaceVariant,modifier=Modifier.weight(1f))
                        Text(if(details)"−" else "+",fontSize=19.sp,color=scheme.onSurfaceVariant)
                    }
                    if(details){
                        listOf("本机名称" to inputDeviceName(),"本机 IP（最近认证）" to pair.localAddress.ifBlank{"—"},
                            (if(paired)"对端目标 IP / 端口" else "候选地址") to (remoteHost+":"+pair.port)).forEach{(label,value)->
                            Row(Modifier.fillMaxWidth().padding(vertical=3.dp)){
                                Text(label,fontSize=12.sp,color=scheme.onSurfaceVariant,modifier=Modifier.weight(1f))
                                Text(value,fontSize=12.sp,color=scheme.onSurface)
                            }
                        }
                    }
                }
                if(!paired&&!remoteBusy){
                    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        TextButton(onClick={if(pair==null)scanRemote() else startRemotePair(pair,remoteHost,remoteManual)},
                            shape=RoundedCornerShape(10.dp),modifier=Modifier.weight(1f).height(44.dp)){
                            NavGlyph("qr",scheme.primary,Modifier.size(20.dp));Spacer(Modifier.width(8.dp));Text(if(pair==null)"扫码配对" else "重试配对")
                        }
                        if(pair!=null)TextButton(onClick={scanRemote()}){Text("重新扫码")}
                    }
                }
            }
        }
        Surface(shape=RoundedCornerShape(10.dp),color=scheme.surface,modifier=Modifier.fillMaxWidth()){
            Column(Modifier.padding(horizontal=18.dp,vertical=12.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text("自动识别",fontSize=14.sp,fontWeight=FontWeight.Medium,color=scheme.onSurfaceVariant,modifier=Modifier.weight(1f))
                    IconButton(onClick={remoteSource="";remoteTranslation="";remoteStatus=""},enabled=remoteSource.isNotEmpty()&&!remoteBusy){
                        NavGlyph("close",scheme.onSurfaceVariant,Modifier.size(20.dp).semantics{contentDescription="清除原文"})
                    }
                }
                BasicTextField(remoteSource,{remoteSource=it.take(2000);remoteTranslation="";remoteStatus=""},enabled=remoteOperation!="translate",
                    modifier=Modifier.fillMaxWidth().heightIn(min=96.dp).padding(vertical=8.dp),
                    textStyle=TextStyle(color=scheme.onSurface,fontSize=22.sp,lineHeight=30.sp),cursorBrush=SolidColor(scheme.primary),
                    decorationBox={inner->Box{if(remoteSource.isEmpty())Text("原文",fontSize=22.sp,color=scheme.onSurfaceVariant.copy(alpha=.65f));inner()}})
                Row(Modifier.fillMaxWidth().padding(bottom=10.dp),horizontalArrangement=Arrangement.End){
                    TextButton(onClick={
                        val raw=remoteSource.trim();val config=api;val online=cloud;val glossary=terms
                        remoteBusy=true;remoteOperation="translate";remoteStatus="";remoteTranslation="";hideKeyboard()
                        remoteWorker.execute{
                            val result=runCatching{process(raw,config,online,"Russian",false,emptyList(),glossary).first}
                            runOnUiThread{remoteBusy=false;remoteOperation="";result.onSuccess{remoteTranslation=it.translated;remoteStatus=it.error}.onFailure{remoteStatus="翻译失败"}}
                        }
                    },enabled=remoteSource.isNotBlank()&&!remoteBusy,shape=RoundedCornerShape(10.dp),modifier=Modifier.height(42.dp)){
                        if(remoteOperation=="translate"){CircularProgressIndicator(Modifier.size(15.dp),strokeWidth=2.dp,color=scheme.primary);Spacer(Modifier.width(8.dp))}
                        NavGlyph("send",LocalContentColor.current,Modifier.size(19.dp));Spacer(Modifier.width(7.dp));Text(if(remoteOperation=="translate")"翻译中" else "翻译")
                    }
                }
                HorizontalDivider(color=scheme.outline.copy(alpha=.55f))
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text("俄语",fontSize=14.sp,fontWeight=FontWeight.Medium,color=scheme.primary,modifier=Modifier.weight(1f))
                    IconButton(onClick={copyText(remoteTranslation)},enabled=remoteTranslation.isNotBlank()){
                        NavGlyph("copy",scheme.primary,Modifier.size(20.dp).semantics{contentDescription="复制译文"})
                    }
                }
                BasicTextField(remoteTranslation,{remoteTranslation=it.take(4096);remoteStatus=""},enabled=remoteOperation!="translate",
                    modifier=Modifier.fillMaxWidth().heightIn(min=104.dp).padding(vertical=8.dp),
                    textStyle=TextStyle(color=scheme.onSurface,fontSize=22.sp,lineHeight=30.sp),cursorBrush=SolidColor(scheme.primary),
                    decorationBox={inner->Box{if(remoteTranslation.isEmpty())Text("译文",fontSize=22.sp,color=scheme.onSurfaceVariant.copy(alpha=.65f));inner()}})
                TextButton(onClick={
                    val p=remotePair?:return@TextButton;val h=remoteHost;val text=remoteTranslation
                    if(text.toByteArray(Charsets.UTF_8).size>4096||text.any{it.code<32||it.code in 127..159||it=='\u2028'||it=='\u2029'}){
                        remoteStatus="仅支持单行文本（4096 字节以内）";return@TextButton
                    }
                    remoteBusy=true;remoteOperation="push";remoteStatus="";hideKeyboard()
                    val manualMode=remoteManual
                    val recent=remoteVerifiedAt>0&&android.os.SystemClock.elapsedRealtime()-remoteVerifiedAt<120_000
                    remoteWorker.execute{
                        val result=runCatching{
                            // Reuse a recently authenticated route. On stale routes, only read-only status
                            // may be retried/discovered. The input itself is never retried.
                            val (candidate,host)=if(manualMode||recent) p to h else {
                                val checked=runCatching{RemoteInputClient.statusInfo(p,h).pair}.getOrNull()
                                if(checked!=null)checked to h else InputDiscovery.resolve(applicationContext,p)?: (p to h)
                            }
                            val result=RemoteInputClient.pushInfo(candidate,host,text)
                            val saved=runCatching{remotePairStore.save(result.pair,host)}.isSuccess
                            Triple(result,result.pair,host) to saved
                        }
                        runOnUiThread{
                            remoteBusy=false;remoteOperation=""
                            remoteStatus=result.fold({
                                val (delivery,candidate,host)=it.first
                                remotePair=candidate;remoteHost=host;remoteVerifiedAt=android.os.SystemClock.elapsedRealtime()
                                (if(delivery.accepted)"已推送" else inputErrorMessage(delivery.error))+(if(it.second)"" else "；地址保存失败")
                            },{remoteVerifiedAt=0;if(it is InputConnectionFailure && it.stage!=InputFailureStage.RESPONSE)inputConnectionMessage(it) else "传输结果未确认"})
                        }
                    }
                },enabled=pushReady,shape=RoundedCornerShape(12.dp),modifier=Modifier.fillMaxWidth().height(48.dp)){
                    if(remoteOperation=="push")CircularProgressIndicator(Modifier.size(17.dp),strokeWidth=2.dp,color=scheme.primary)
                    else NavGlyph("send",if(pushReady)scheme.primary else scheme.onSurfaceVariant,Modifier.size(19.dp))
                    Spacer(Modifier.width(8.dp));Text(if(remoteOperation=="push")"推送中" else "推送到电脑")
                }
                val hint=remoteStatus.ifBlank{if(!paired&&remoteTranslation.isNotBlank())"推送需完成配对" else ""}
                if(hint.isNotBlank())Text(hint,fontSize=12.sp,color=scheme.onSurfaceVariant,modifier=Modifier.padding(top=9.dp,bottom=2.dp))
            }
        }
    }
    private fun resetPhoto(){
        photoBitmap=null;photoTranslatedBitmap=null;photoShowTranslation=true
        photoSaved=false;photoError="";galleryMessage=""
    }
    private fun openPhoto(){
        if(photoBusy)return
        photoSessionId=null
        resetPhoto();photoDialog=true
        cameraGranted=androidx.core.content.ContextCompat.checkSelfPermission(this,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED
        if(!cameraGranted)cameraPermission.launch(Manifest.permission.CAMERA)
    }
    private fun closePhoto(){
        if(photoBusy)return
        photoDialog=false;resetPhoto()
        val id=photoSessionId;photoSessionId=null
        summarizeFinishedPhotoSession(id)
        photoWorker.execute{regionTranslator.close()}
    }
    private fun summarizeFinishedPhotoSession(id:Long?){
        if(id==null||recording||finishing||pending>0||!cloud||!networkConnected||api.key.isBlank())return
        val session=sessionFor(id)?:return
        if(needsSessionSummary(session))summarize(session)
    }
    private fun capturePhoto(frame:android.graphics.Bitmap){
        if(photoBusy||photoBitmap!=null){frame.recycle();return}
        val sessionId:Long?=null
        photoSessionId=sessionId
        val time=System.currentTimeMillis()
        val config=api;val online=cloud&&networkConnected&&config.key.isNotBlank()
        val target=photoTarget;val language=photoLanguage
        val context=sessionId?.let{sessionFor(it)?.items?.takeLast(8)}.orEmpty()
        photoBitmap=frame;photoTranslatedBitmap=null;photoShowTranslation=true;photoBusy=true;photoError="";photoSaved=false
        photoWorker.execute{
            val original=runCatching{photoAttachments.saveBitmap(frame)}.getOrNull()
            if(original==null){
                runOnUiThread{photoBusy=false;photoError="无法保存照片"}
                return@execute
            }
            val placeholder=photoSegment("","","",target,time,"正在识别…").copy(photoAttachment=original)
            val saved=java.util.concurrent.FutureTask { appendCapturedPhoto(placeholder,sessionId);photoSaved=true }
            runOnUiThread(saved);saved.get()
            val regions=runCatching{regionTranslator.analyze(frame,language,target,config,online,false)}.getOrNull()
            val translated=regions?.let{r->
                try{if(r.translatedCount>0)compositePhoto(frame,r.overlay) else null}finally{r.overlay.recycle()}
            }
            val overlayId=translated?.let{runCatching{photoAttachments.saveBitmap(it)}.getOrNull()}.orEmpty()
            val raw=regions?.source.orEmpty()
            val text=regions?.translation.orEmpty()
            val item=photoSegment(raw,text,mixedCode(raw,engine.detectText(raw)),target,time,
                if(raw.isBlank())"未识别到文字" else if(overlayId.isBlank())"暂无覆盖译文" else "",
                confidence=regions?.confidence?:-1).copy(photoAttachment=original,translatedPhotoAttachment=overlayId)
            val updated=java.util.concurrent.FutureTask {
                updateCapturedPhoto(item)
                if(photoBitmap===frame){
                    photoTranslatedBitmap=translated?.takeIf{overlayId.isNotBlank()}
                    photoShowTranslation=photoTranslatedBitmap!=null;photoBusy=false
                    photoError=if(overlayId.isBlank()&&!online)"暂无覆盖译文" else ""
                }
            }
            runOnUiThread(updated);updated.get()
            // Keep network I/O off the shutter and preview workers.
            if(online){
                runCatching{photoVisionWorker.execute{
                    if(!engine.hasInternetConnection())return@execute
                    val vision=if(visionAvailable(config))runCatching{engine.readPhoto(config,frame,target,context,regions?.regions.orEmpty())}.getOrNull() else null
                    val lines=regions?.pairs.orEmpty()
                    val direct=if(vision==null&&lines.isNotEmpty())runCatching{
                        engine.translatePhotoRegions(config,lines.map{it.region.text},target)
                    }.getOrNull() else null
                    val corrected=lines.mapIndexed{i,pair->
                        pair.copy(translation=(vision?.regionTranslations?.get(i)?:direct?.getOrNull(i))?.takeIf{it.isNotBlank()}?:pair.translation)
                    }
                    val enhanced=if((vision?.regionTranslations?.isNotEmpty()==true||direct!=null)&&corrected.any{it.translation.isNotBlank()&&it.translation!=it.region.text}){
                        runCatching{
                            val patch=renderPhotoOverlay(frame,corrected)
                            try{compositePhoto(frame,patch)}finally{patch.recycle()}
                        }.getOrNull()
                    }else null
                    val enhancedId=enhanced?.let{runCatching{photoAttachments.saveBitmap(it)}.getOrNull()}.orEmpty()
                    val source=vision?.source?.ifBlank{raw}?:raw
                    val translation=vision?.translation?.ifBlank{text}?:direct?.joinToString("\n")?:text
                    val revised=item.copy(raw=source,corrected=source,translated=translation,
                        language=vision?.language?.ifBlank{item.language}?:item.language,
                        error=if(source.isBlank())"未识别到文字" else if(enhancedId.isBlank()&&overlayId.isBlank())"暂无覆盖译文" else "",
                        visionRead=vision!=null,visionNotes=vision?.notes.orEmpty(),
                        translatedPhotoAttachment=enhancedId.ifBlank{overlayId})
                    runOnUiThread{
                        val session=sessions.firstOrNull{it.items.any{entry->entry.photoAttachment==original}}
                        val previous=session?.items?.firstOrNull{it.photoAttachment==original}
                        if(session!=null&&summaryBusy!=session.time&&previous==item&&cloud&&api==config){
                            updateCapturedPhoto(revised)
                            if(enhancedId.isNotBlank())photoAttachments.removeUnused(setOf(overlayId),attachmentIds(sessions))
                            if(photoBitmap===frame){
                                if(enhancedId.isNotBlank())photoTranslatedBitmap=enhanced
                                photoError=if(revised.translatedPhotoAttachment.isBlank())"暂无覆盖译文" else ""
                            }
                        }else photoAttachments.removeUnused(setOf(enhancedId),attachmentIds(sessions))
                    }
                }}
            }
        }
    }
    private fun updateCapturedPhoto(item:Segment){
        val session=sessions.firstOrNull{it.items.any{entry->entry.photoAttachment==item.photoAttachment}}?:return
        val updated=session.copy(items=session.items.map{entry->if(entry.photoAttachment==item.photoAttachment)item else entry},summary="")
        persist(updated);if(current?.time==updated.time)current=updated
    }
    private fun appendCapturedPhoto(item:Segment,sessionId:Long?){
        val chosen=sessionId?.let{sessionFor(it)}
        if(chosen!=null){
            val pos=chosen.items.size
            val updated=chosen.copy(items=chosen.items+item,summary="")
            persist(updated)
            if(current?.time==chosen.time){
                current=updated
                for(index in playbackOrder.mark(pos)){
                    val ready=current?.items?.getOrNull(index)
                    if(autoSpeak&&ready!=null&&ready.soundEvent.isBlank()&&!ready.photoInput&&ready.translated.isNotBlank())speak(ready.translated,ready.target)
                }
            }
        }else{
            val now=maxOf(item.time,(sessions.maxOfOrNull{it.time}?:0L)+1L)
            persist(Session("照片翻译",listOf(item),time=now))
        }
    }
    private fun saveGallery(bitmap:android.graphics.Bitmap){
        if(galleryBusy)return
        if(android.os.Build.VERSION.SDK_INT<29&&androidx.core.content.ContextCompat.checkSelfPermission(this,Manifest.permission.WRITE_EXTERNAL_STORAGE)!=PackageManager.PERMISSION_GRANTED){
            pendingGallery=bitmap;storagePermission.launch(Manifest.permission.WRITE_EXTERNAL_STORAGE);return
        }
        galleryBusy=true;galleryMessage=""
        photoWorker.execute{
            val result=runCatching{exportPhoto(applicationContext,bitmap)}
            runOnUiThread{galleryBusy=false;galleryRevision++;galleryMessage=if(result.isSuccess)"已保存到相册" else "无法保存到相册"}
        }
    }
    @Composable private fun PhotoPage(){
        var sourceMenu by remember{mutableStateOf(false)}
        var targetMenu by remember{mutableStateOf(false)}
        var privacyNotice by remember{mutableStateOf(false)}
        val frozen=photoBitmap
        val online=cloud&&networkConnected&&api.key.isNotBlank()
        Dialog(onDismissRequest={closePhoto()},properties=DialogProperties(usePlatformDefaultWidth=false,dismissOnBackPress=!photoBusy,dismissOnClickOutside=false)){
            Surface(Modifier.fillMaxSize(),color=Color.Black){
                Column(Modifier.fillMaxSize().safeDrawingPadding()){
                    Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
                        IconButton(onClick={closePhoto()},enabled=!photoBusy){NavGlyph("close",Color.White,Modifier.size(23.dp).semantics{contentDescription="关闭"})}
                        Text("拍照翻译",fontSize=18.sp,fontWeight=FontWeight.Medium,color=Color.White,modifier=Modifier.weight(1f))
                        if(recording)Text("传译中",fontSize=12.sp,color=Color(0xFFFF7069))
                        Spacer(Modifier.width(12.dp))
                        NetworkModeButton(cloud,if(online)"联网模式，查看隐私说明" else if(cloud)"联网不可用，查看隐私说明" else "本地模式，查看隐私说明",onCamera=true,unavailable=cloud&&!online){privacyNotice=true}
                    }
                    if(frozen==null){
                        Row(Modifier.fillMaxWidth().padding(horizontal=14.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                            Box{
                                TextButton(onClick={sourceMenu=true},enabled=!photoBusy){Text(if(photoLanguage=="auto")"自动识别" else languageName(photoLanguage),color=Color.White)}
                                DropdownMenu(expanded=sourceMenu,onDismissRequest={sourceMenu=false}){
                                    for(code in listOf("auto","zh","ru","en"))DropdownMenuItem(text={Text(if(code=="auto")"自动识别" else languageName(code))},onClick={photoLanguage=code;sourceMenu=false})
                                }
                            }
                            Text("→",color=Color.White)
                            Box{
                                TextButton(onClick={targetMenu=true},enabled=!photoBusy){Text(languageName(photoTarget),color=Color.White)}
                                DropdownMenu(expanded=targetMenu,onDismissRequest={targetMenu=false}){
                                    for(code in listOf("zh","ru","en"))DropdownMenuItem(text={Text(languageName(code))},onClick={photoTarget=code;targetMenu=false})
                                }
                            }
                        }
                        if(cameraGranted){
                            CameraTranslationPreview(this@MainActivity,regionTranslator,photoLanguage,photoTarget,api,online,!photoBusy,
                                onCapture={capturePhoto(it)},onError={photoError=it},modifier=Modifier.weight(1f).fillMaxWidth()){
                                shutter,ready,lenses->
                                PhotoCaptureControls(shutter,ready,lenses)
                            }
                        }else{
                            Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                                TextButton(onClick={cameraPermission.launch(Manifest.permission.CAMERA)}){Text("允许相机访问",color=Color.White)}
                            }
                            PhotoCaptureControls({},false)
                        }
                    }else{
                        val visible=if(photoShowTranslation)photoTranslatedBitmap?:frozen else frozen
                        Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                            Image(visible.asImageBitmap(),"照片",Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                            if(photoBusy)Surface(color=Color.Black.copy(alpha=.72f),shape=corner){
                                Row(Modifier.padding(12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                    CircularProgressIndicator(Modifier.size(16.dp),color=Color.White,strokeWidth=2.dp)
                                    Text("识别中…",color=Color.White,fontSize=13.sp)
                                }
                            }
                        }
                        Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),horizontalArrangement=Arrangement.Center){
                            TextButton(onClick={photoShowTranslation=false},enabled=!photoBusy){Text("原图",color=if(!photoShowTranslation)Color.White else Color.LightGray)}
                            TextButton(onClick={photoShowTranslation=true},enabled=!photoBusy&&photoTranslatedBitmap!=null){Text("译文",color=if(photoShowTranslation&&photoTranslatedBitmap!=null)Color.White else Color.Gray)}
                        }
                        if(photoSaved&&photoSessionId!=null)Text("已加入会话",fontSize=12.sp,color=Color.White.copy(alpha=.75f),modifier=Modifier.align(Alignment.CenterHorizontally))
                        Row(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=8.dp),horizontalArrangement=Arrangement.SpaceBetween){
                            TextButton(onClick={resetPhoto()},enabled=!photoBusy){Text("继续拍摄",color=Color.White)}
                            TextButton(onClick={saveGallery(visible)},enabled=!photoBusy&&!galleryBusy){Text("保存到相册",color=Color.White)}
                        }
                    }
                    if(photoError.isNotBlank())Text(photoError,fontSize=12.sp,color=Color(0xFFFFB568),modifier=Modifier.padding(horizontal=16.dp,vertical=6.dp))
                    if(galleryMessage.isNotBlank())Text(galleryMessage,fontSize=12.sp,color=Color.White,modifier=Modifier.align(Alignment.CenterHorizontally).padding(bottom=8.dp))
                }
            }
        }
        if(privacyNotice)AlertDialog(onDismissRequest={privacyNotice=false},
            title={Text(if(online)"网络模式" else "离线模式")},
            text={Text(if(online)"识别文字及拍摄的照片可能发送至您配置的 API。" else "识别与翻译均在本机完成。")},
            confirmButton={TextButton(onClick={privacyNotice=false}){Text("完成")}})
    }
    private fun openGalleryPicker(){
        runCatching{pickPhoto.launch("image/*")}.onFailure{photoError="无法打开照片。"}
    }
    private fun openPhotoGallery(){
        val permission=if(android.os.Build.VERSION.SDK_INT>=33)Manifest.permission.READ_MEDIA_IMAGES else Manifest.permission.READ_EXTERNAL_STORAGE
        if(!requestedGalleryRead&&androidx.core.content.ContextCompat.checkSelfPermission(this,permission)!=PackageManager.PERMISSION_GRANTED){
            requestedGalleryRead=true;galleryReadPermission.launch(permission)
        }else openGalleryPicker()
    }
    @Composable private fun PhotoCaptureControls(shutter:()->Unit,ready:Boolean,lenses:@Composable ()->Unit={}){
        var thumbnail by remember{mutableStateOf<android.graphics.Bitmap?>(null)}
        LaunchedEffect(galleryRevision){
            thumbnail=withContext(Dispatchers.IO){latestGalleryThumbnail(applicationContext)}
        }
        val circle=androidx.compose.foundation.shape.CircleShape
        Box(Modifier.fillMaxWidth().heightIn(min=92.dp).padding(horizontal=24.dp,vertical=12.dp)){
            Box(Modifier.align(Alignment.CenterStart).size(48.dp).clip(circle)
                .background(Color(0xFF24262A)).border(1.dp,Color.White.copy(alpha=.28f),circle)
                .clickable(enabled=!photoBusy,onClick={openPhotoGallery()}).semantics{contentDescription="相册"},
                contentAlignment=Alignment.Center){
                thumbnail?.let{Image(it.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)}
                    ?:Canvas(Modifier.size(24.dp)){
                        val stroke=1.5.dp.toPx();val w=size.width;val h=size.height
                        drawRoundRect(Color.White,Offset(w*.08f,h*.10f),Size(w*.84f,h*.80f),androidx.compose.ui.geometry.CornerRadius(w*.10f),style=Stroke(stroke))
                        drawCircle(Color.White,w*.09f,center=Offset(w*.33f,h*.35f),style=Stroke(stroke))
                        drawPath(Path().apply{moveTo(w*.12f,h*.76f);lineTo(w*.39f,h*.50f);lineTo(w*.57f,h*.66f);lineTo(w*.72f,h*.40f);lineTo(w*.89f,h*.62f)},Color.White,style=Stroke(stroke,cap=StrokeCap.Round))
                    }
            }
            Box(Modifier.align(Alignment.Center).size(64.dp).clip(circle)
                .border(2.dp,if(ready)Color(0xFF2859CC) else Color.Gray,circle)
                .clickable(enabled=ready,onClick=shutter).semantics{contentDescription="拍照"},
                contentAlignment=Alignment.Center){
                Box(Modifier.size(54.dp).background(Color.Black.copy(alpha=.12f),circle))
            }
            Box(Modifier.align(Alignment.CenterEnd).size(48.dp),contentAlignment=Alignment.Center){lenses()}
        }
    }
    private fun copyText(value:String){
        val cm=getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
        cm.setPrimaryClip(android.content.ClipData.newPlainText("Interpreter",value))
    }
    private fun translateTyped() {
        if(textBusy || draft.isBlank()) return
        val raw=draft.trim(); val config=api; val online=cloud; val dir=direction; val glossary=terms
        textBusy=true; textResult=null
        network.execute {
            val result=process(raw,config,online,dir,false,emptyList(),glossary)
            runOnUiThread { if(draft.trim()==raw&&direction==dir&&cloud==online)textResult=result.first; if(cloud==online)mergeTerms(result.second); textBusy=false }
        }
    }
    private fun process(raw:String,config:ApiConfig,online:Boolean,dir:String,speech:Boolean,context:List<Segment>,glossary:List<Term>,source:String=mixedCode(raw,engine.detectText(raw)),onLocal:((Segment)->Unit)?=null):Pair<Segment,List<Term>> {
        val lang=source.ifBlank{engine.detectText(raw)}
        val target=engine.targetFor(lang,dir)
        val base=Segment(raw,language=lang,target=target)
        val local=runCatching{engine.offline(raw,lang,target,glossary=glossary)}
        if(local.isSuccess)onLocal?.invoke(base.copy(translated=local.getOrThrow()))
        if(online&&config.key.isNotBlank()){
            try{
                val a=engine.analyze(config,raw,context,glossary,target,speech,lang)
                val corrected=if(speech&&correctionKeepsScripts(raw,a.corrected))a.corrected else raw
                return base.copy(corrected=corrected,translated=a.translated,scene=a.scene) to a.terms
            }catch(e:Exception){
                return base.copy(translated=local.getOrDefault(""),error="云端翻译失败"+if(local.isFailure)"，请检查网络或下载离线模型" else "，已使用离线译文") to emptyList()
            }
        }
        return base.copy(translated=local.getOrDefault(""),error=if(local.isFailure)"离线翻译不可用，请在设置中下载语言包" else "") to emptyList()
    }
    private fun mergeTerms(found:List<Term>) {
        if(found.isEmpty())return
        val list=terms.toMutableList()
        for(t in found) {
            val i=list.indexOfFirst { it.ru.equals(t.ru,true)&&it.zh==t.zh }
            if(i>=0){val old=list[i];list[i]=old.copy(count=old.count+1,category=if(old.category=="未分类")t.category else old.category,example=old.example.ifBlank{t.example})} else list.add(t)
        }
        terms=list; archive.saveTerms(terms)
    }
    private fun timeLabel(time:Long)=java.text.SimpleDateFormat("HH:mm",Locale.getDefault()).format(java.util.Date(time))
    private fun newGroup(items:List<Segment>,index:Int)=startsNewGroup(items.getOrNull(index-1)?.time,items[index].startTime)
    @Composable private fun EditableCaption(value:String,before:String?,color:Color,fontSize:Int,lineHeight:Int,source:Boolean,rotation:Float=0f,onEdit:(TextRange)->Unit){
        val scheme=MaterialTheme.colorScheme
        var layout by remember(value){mutableStateOf<TextLayoutResult?>(null)}
        val accent=if(source)scheme.primary else if(isSystemInDarkTheme())Color(0xFFD3E0FF) else Color(0xFF123A91)
        val annotated=remember(value,before,accent,scheme.primary){
            buildAnnotatedString{
                append(value)
                changedRanges(before,value).forEach{range->
                    addStyle(SpanStyle(color=accent,background=scheme.primary.copy(alpha=.13f),fontWeight=FontWeight.SemiBold,textDecoration=TextDecoration.Underline),range.first,range.last+1)
                }
            }
        }
        Text(annotated,fontSize=fontSize.sp,lineHeight=lineHeight.sp,color=color,
            fontWeight=FontWeight.Normal,
            onTextLayout={layout=it},modifier=Modifier.fillMaxWidth().rotate(rotation).pointerInput(value,rotation){
                detectTapGestures(onTap={point->
                    val l=layout?:return@detectTapGestures
                    if(value.isNotEmpty()){
                        val offset=l.getOffsetForPosition(point).coerceIn(0,value.lastIndex)
                        onEdit(l.getWordBoundary(offset))
                    }
                })
            }.semantics{contentDescription=value})
    }
    @Composable private fun SentenceEditDialog(request:SentenceEdit){
        var value by remember{mutableStateOf(TextFieldValue(request.before,request.selection))}
        val focus=remember{FocusRequester()}
        val keyboard=LocalSoftwareKeyboardController.current
        AlertDialog(onDismissRequest={sentenceEdit=null},title={Text(if(request.source)"编辑原文" else "编辑译文")},
            text={
                OutlinedTextField(value,{value=it},modifier=Modifier.fillMaxWidth().focusRequester(focus),minLines=3,maxLines=7)
                LaunchedEffect(Unit){focus.requestFocus();keyboard?.show()}
            },confirmButton={TextButton(onClick={saveSentenceEdit(request,value.text.trim());sentenceEdit=null},enabled=value.text.isNotBlank()&&value.text.trim()!=request.before){Text("保存")}},
            dismissButton={TextButton(onClick={sentenceEdit=null}){Text("取消")}})
    }
    private fun sessionFor(id:Long)=current?.takeIf{it.time==id}?:sessions.firstOrNull{it.time==id}
    private fun replaceSentence(id:Long,index:Int,expected:Int,next:Segment):Boolean{
        val s=sessionFor(id)?:return false
        val old=s.items.getOrNull(index)?:return false
        if(!canReplaceRevision(old,expected))return false
        val list=s.items.toMutableList();list[index]=next
        val updated=s.copy(items=list,summary="")
        if(current?.time==id)current=updated
        persist(updated)
        return true
    }
    private fun saveSentenceEdit(request:SentenceEdit,value:String){
        val s=sessionFor(request.session)?:return
        val old=s.items.getOrNull(request.index)?:return
        val revision=old.manualRevision+1
        val next=if(request.source){
            val lang=asrLanguage(Recognition(value,engine.detectText(value)))
            val target=old.target.ifBlank{conversationTarget(lang,value,nativeLanguage,partnerLanguage)}
            old.copy(corrected=value,translated="",language=lang,target=target,error="重新翻译中",
                manualRevision=revision,sourceBeforeEdit=old.sourceBeforeEdit?:request.before,
                translationBeforeEdit=old.translationBeforeEdit?:old.translated.takeIf{it.isNotBlank()})
        }else old.copy(translated=value,error="",manualRevision=revision,translationBeforeEdit=old.translationBeforeEdit?:request.before)
        if(!replaceSentence(request.session,request.index,old.manualRevision,next)||!request.source)return
        val online=cloud;val config=api;val glossary=terms;val context=s.items.take(request.index)
        editWorker.execute{
            val a=if(online&&config.key.isNotBlank())runCatching{engine.analyze(config,value,context,glossary,next.target,false,next.language)}.getOrNull() else null
            val translated=a?.translated?:runCatching{engine.offline(value,next.language,next.target,glossary=glossary)}.getOrDefault("")
            val updated=next.copy(translated=translated,scene=a?.scene?:next.scene,error=if(translated.isBlank())"重新翻译失败，点按原文重试" else if(a==null&&online&&config.key.isNotBlank())"本地译文" else "")
            runOnUiThread{replaceSentence(request.session,request.index,revision,updated)}
        }
    }
    @Composable private fun CaptionPair(s:Segment,sessionId:Long,index:Int,flipTranslation:Boolean=false){
        val scheme=MaterialTheme.colorScheme
        if(s.assistantInput&&page!="live"){
            Surface(Modifier.fillMaxWidth().padding(vertical=6.dp),shape=RoundedCornerShape(12.dp),color=scheme.primary.copy(alpha=.10f)){
                Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Text("AI 辅助表达",fontSize=11.sp,color=scheme.primary,modifier=Modifier.weight(1f))
                        Text(java.text.SimpleDateFormat("HH:mm:ss",Locale.getDefault()).format(java.util.Date(s.time)),fontSize=10.sp,color=scheme.onSurfaceVariant)
                        IconButton(onClick={speak(s.translated,s.target)},modifier=Modifier.size(32.dp)){NavGlyph("speaker",scheme.primary,Modifier.size(18.dp))}
                    }
                    SelectionContainer{Text(s.raw,fontSize=15.sp,color=scheme.primary,modifier=Modifier.rotate(conversationRotation(flipTranslation,s.language,s.raw,nativeLanguage)))}
                    SelectionContainer{Text(s.translated,fontSize=19.sp,color=scheme.onSurface,modifier=Modifier.rotate(conversationRotation(flipTranslation,s.target,s.translated,nativeLanguage)))}
                }
            }
            return
        }
        val done=s.translated.isNotBlank()
        val typedColor=scheme.primary
        val live=page=="live"
        val rawColor=if(live||!done)scheme.onSurfaceVariant else scheme.onSurface
        val latest=live&&index==current?.items?.lastIndex
        var expanded by remember(s.translated){mutableStateOf(false)}
        if(expanded)Dialog(onDismissRequest={expanded=false},properties=DialogProperties(usePlatformDefaultWidth=false)){
            var flipped by remember{mutableStateOf(flipTranslation&&s.target!=nativeLanguage)}
            Surface(Modifier.fillMaxSize(),color=scheme.background){
                Column(Modifier.fillMaxSize().safeDrawingPadding().padding(22.dp)){
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        IconButton(onClick={expanded=false}){NavGlyph("close",scheme.onSurface,Modifier.size(26.dp).semantics{contentDescription="关闭"})}
                        Spacer(Modifier.weight(1f))
                        IconButton(onClick={flipped=!flipped}){NavGlyph("face_flip",scheme.primary,Modifier.size(26.dp).semantics{contentDescription="旋转译文 180 度"})}
                        IconButton(onClick={speak(s.translated,s.target)}){NavGlyph("speaker",scheme.primary,Modifier.size(25.dp).semantics{contentDescription="朗读"})}
                    }
                    Box(Modifier.weight(1f).fillMaxWidth().rotate(if(flipped)180f else 0f),contentAlignment=Alignment.Center){
                        Text(s.translated,fontSize=36.sp,lineHeight=48.sp,fontWeight=FontWeight.Medium,modifier=Modifier.verticalScroll(rememberScrollState()))
                    }
                }
            }
        }
        var showRaw by remember(s.raw){mutableStateOf(false)}
        val corrected=s.corrected.isNotBlank()&&s.corrected!=s.raw
        val originalRotation=conversationRotation(flipTranslation,s.language,s.corrected.ifBlank{s.raw},nativeLanguage)
        val translatedRotation=conversationRotation(flipTranslation,s.target,s.translated,nativeLanguage)
        Column(Modifier.fillMaxWidth().padding(vertical=8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            if(!live||s.photoInput)Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(7.dp)){
                Text(java.text.SimpleDateFormat("HH:mm:ss",Locale.getDefault()).format(java.util.Date(s.startTime)),
                    fontSize=10.sp,letterSpacing=.25.sp,color=scheme.onSurfaceVariant.copy(alpha=.78f),
                    fontWeight=FontWeight.Medium)
                if(s.photoInput){
                    NavGlyph("camera",scheme.onSurfaceVariant,Modifier.size(13.dp))
                    Text("照片文字",fontSize=10.sp,color=scheme.onSurfaceVariant,fontWeight=FontWeight.Medium)
                    if(s.photoConfidence in 0..59&&s.manualRevision==0)Text("待核对",fontSize=10.sp,color=scheme.onSurfaceVariant)
                }else if(s.typedInput)Text("键入",fontSize=10.sp,color=typedColor,fontWeight=FontWeight.Medium)
                if(done&&s.soundEvent.isBlank()&&!s.photoInput){
                    Spacer(Modifier.weight(1f))
                    Box(Modifier.size(32.dp).clickable{speak(s.translated,s.target)}.semantics{contentDescription="朗读译文"},contentAlignment=Alignment.Center){
                        NavGlyph("speaker",scheme.onSurfaceVariant,Modifier.size(17.dp))
                    }
                }
            }
            if(s.soundEvent.isNotBlank()){
                Text(soundEventText(s.soundEvent),modifier=Modifier.fillMaxWidth().rotate(conversationRotation(flipTranslation,"zh","",nativeLanguage)),fontSize=14.sp,fontWeight=FontWeight.Medium,color=scheme.onSurfaceVariant)
                Text(s.translated.ifBlank{localizedSoundEvent(s.soundEvent,s.target.ifBlank{"ru"})},
                    modifier=Modifier.fillMaxWidth().rotate(translatedRotation),
                    fontSize=14.sp,fontWeight=FontWeight.Medium,color=scheme.onSurfaceVariant)
                return@Column
            }
            if(s.photoAttachment.isNotBlank())PhotoThumbnail(s.photoAttachment)
            if(s.photoInput&&s.visionNotes.isNotBlank()){
                var expanded by remember(s.visionNotes){mutableStateOf(false)}
                Text(if(expanded)"收起照片说明" else "照片说明 ›",fontSize=12.sp,color=scheme.primary,modifier=Modifier.clickable{expanded=!expanded}.padding(vertical=3.dp))
                if(expanded)SelectionContainer{Text(s.visionNotes,fontSize=13.sp,lineHeight=19.sp,color=scheme.onSurfaceVariant)}
            }
            if(live&&s.assistantInput)Text("助手发言",fontSize=13.sp,color=scheme.primary)
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Box(Modifier.weight(1f)){
            if(s.assistantInput)Text(s.raw,color=scheme.primary,fontSize=16.sp,modifier=Modifier.rotate(originalRotation))
            else if(showRaw)SelectionContainer{Text(s.raw,fontSize=14.sp,lineHeight=21.sp,color=rawColor,modifier=Modifier.fillMaxWidth().rotate(originalRotation))}
            else if(s.corrected.isNotBlank()||s.raw.isNotBlank()){
                val displayed=s.corrected.ifBlank{s.raw}
                EditableCaption(displayed,s.sourceBeforeEdit,rawColor,14,21,true,rotation=originalRotation){range->
                    sentenceEdit=SentenceEdit(sessionId,index,true,displayed,range)
                }
            }
            }
            if(live&&done){
                IconButton(onClick={speak(s.translated,s.target)},modifier=Modifier.size(40.dp)){NavGlyph("speaker",scheme.onSurfaceVariant,Modifier.size(19.dp).semantics{contentDescription="朗读译文"})}
                IconButton(onClick={expanded=true},modifier=Modifier.size(40.dp)){NavGlyph("expand",scheme.onSurfaceVariant,Modifier.size(20.dp).semantics{contentDescription="放大译文"})}
            }
            }
            AnimatedVisibility(visible=done,enter=fadeIn(tween(220))+expandVertically(tween(180),expandFrom=Alignment.Top)){
                val ink=if(!live||latest)scheme.primary else scheme.onSurface
                if(s.assistantInput)Text(s.translated,color=scheme.primary,fontSize=25.sp,lineHeight=33.sp,modifier=Modifier.rotate(translatedRotation))
                else EditableCaption(s.translated,s.translationBeforeEdit,ink,if(live)21 else 19,if(live)30 else 27,false,rotation=translatedRotation){range->
                    sentenceEdit=SentenceEdit(sessionId,index,false,s.translated,range)
                }
            }
            if(s.error.isNotBlank())Text(s.error,fontSize=11.sp,color=scheme.onSurfaceVariant)
            if(s.manualRevision>0)Row(verticalAlignment=Alignment.CenterVertically){
                Text("已修正",fontSize=11.sp,color=scheme.primary)

            }
            if(corrected&&showRaw)Text("显示校正文本",fontSize=11.sp,color=scheme.onSurfaceVariant,modifier=Modifier.clickable{showRaw=false})
            else if(corrected)Text("原文",fontSize=11.sp,color=scheme.onSurfaceVariant,modifier=Modifier.clickable{showRaw=true})
        }
    }
    @Composable private fun PhotoThumbnail(name:String){
        val scheme=MaterialTheme.colorScheme
        var bitmap by remember(name){mutableStateOf<android.graphics.Bitmap?>(null)}
        var failed by remember(name){mutableStateOf(false)}
        LaunchedEffect(name){
            bitmap=withContext(Dispatchers.IO){runCatching{
                photoOcr.decode(android.net.Uri.fromFile(photoAttachments.file(name)?:error("Missing photo")),360)
            }.getOrNull()}
            failed=bitmap==null
        }
        Surface(Modifier.fillMaxWidth().clickable(enabled=!failed){photoViewer=name},shape=RoundedCornerShape(10.dp),color=scheme.surfaceVariant){
            Row(Modifier.padding(8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                bitmap?.let{Image(it.asImageBitmap(),"会话照片",Modifier.size(84.dp,64.dp).clip(RoundedCornerShape(6.dp)),contentScale=ContentScale.Crop)}
                    ?:NavGlyph("camera",scheme.onSurfaceVariant,Modifier.size(32.dp))
                Text(if(failed)"照片不可用" else "查看照片",fontSize=14.sp,modifier=Modifier.weight(1f))
                if(!failed)Text("›",fontSize=22.sp,color=scheme.onSurfaceVariant)
            }
        }
    }
    @Composable private fun PhotoViewer(name:String){
        val item=sessions.asSequence().flatMap{it.items.asSequence()}.firstOrNull{it.photoAttachment==name}
        val translatedName=item?.translatedPhotoAttachment.orEmpty()
        var showTranslation by remember(name){mutableStateOf(translatedName.isNotBlank())}
        val selected=if(showTranslation&&translatedName.isNotBlank())translatedName else name
        var image by remember(selected){mutableStateOf<android.graphics.Bitmap?>(null)}
        var failed by remember(selected){mutableStateOf(false)}
        var scale by remember(name){mutableFloatStateOf(1f)}
        var pan by remember(name){mutableStateOf(Offset.Zero)}
        val transform=rememberTransformableState{zoom,offset,_->
            scale=(scale*zoom).coerceIn(1f,6f);pan=if(scale==1f)Offset.Zero else pan+offset
        }
        LaunchedEffect(selected){
            image=withContext(Dispatchers.IO){runCatching{
                photoOcr.decode(android.net.Uri.fromFile(photoAttachments.file(selected)?:error("Missing photo")),4096)
            }.getOrNull()}
            failed=image==null
        }
        LaunchedEffect(name){galleryMessage=""}
        Dialog(onDismissRequest={photoViewer=null},properties=DialogProperties(usePlatformDefaultWidth=false)){
            Surface(Modifier.fillMaxSize(),color=Color.Black){
                Column(Modifier.fillMaxSize().safeDrawingPadding()){
                    Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
                        Text("照片",fontSize=18.sp,color=Color.White,modifier=Modifier.weight(1f))
                        TextButton(onClick={photoViewer=null}){Text("完成",color=Color.White)}
                    }
                    Box(Modifier.weight(1f).fillMaxWidth().clip(RoundedCornerShape(0.dp)).transformable(transform)
                        .pointerInput(name){detectTapGestures(onDoubleTap={scale=if(scale>1f)1f else 2.5f;pan=Offset.Zero})},contentAlignment=Alignment.Center){
                        image?.let{Image(it.asImageBitmap(),"会话照片",Modifier.fillMaxSize().graphicsLayer{
                            scaleX=scale;scaleY=scale;translationX=pan.x.coerceIn(-size.width*(scale-1)/2,size.width*(scale-1)/2);translationY=pan.y.coerceIn(-size.height*(scale-1)/2,size.height*(scale-1)/2)
                        },contentScale=ContentScale.Fit)}
                        if(image==null){if(failed)Text("无法读取照片。",color=Color.White) else CircularProgressIndicator(color=Color.White)}
                    }
                    Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.Center){
                        TextButton(onClick={showTranslation=false}){Text("原图",color=if(!showTranslation)Color.White else Color.Gray)}
                        TextButton(onClick={showTranslation=true},enabled=translatedName.isNotBlank()){Text("译文",color=if(showTranslation)Color.White else Color.Gray)}
                        Spacer(Modifier.weight(1f))
                        TextButton(onClick={image?.let{saveGallery(it)}},enabled=image!=null&&!galleryBusy){Text("保存到相册",color=Color.White)}
                    }
                    if(galleryMessage.isNotBlank())Text(galleryMessage,fontSize=12.sp,color=Color.White,modifier=Modifier.align(Alignment.CenterHorizontally).padding(bottom=8.dp))
                }
            }
        }
    }
    @Composable private fun PartialCaption(value:String,language:String){
        var previous by remember{mutableStateOf("")}
        var unchanged by remember{mutableIntStateOf(0)}
        val reveal=remember{Animatable(1f)}
        LaunchedEffect(value){
            unchanged=commonPrefixLength(previous,value)
            previous=value
            reveal.snapTo(.25f)
            reveal.animateTo(1f,tween(180))
        }
        val color=MaterialTheme.colorScheme.onSurfaceVariant
        val prefix=unchanged.coerceAtMost(value.length)
        val display=buildAnnotatedString{
            withStyle(SpanStyle(color=color)){append(value.substring(0,prefix))}
            withStyle(SpanStyle(color=color.copy(alpha=.35f+.65f*reveal.value))){append(value.substring(prefix))}
        }
        Row(Modifier.fillMaxWidth().padding(vertical=5.dp).rotate(conversationRotation(invertedTranslation,language,value,nativeLanguage)),verticalAlignment=Alignment.CenterVertically){
            Text(display,fontSize=14.sp,lineHeight=21.sp,modifier=Modifier.weight(1f,fill=false))
            Spacer(Modifier.width(5.dp))

        }
    }
    @Composable private fun GroupTime(s:Segment){
        Row(Modifier.fillMaxWidth().padding(top=14.dp,bottom=4.dp),verticalAlignment=Alignment.CenterVertically){
            Text(timeLabel(s.startTime),fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
            Spacer(Modifier.width(10.dp))
            HorizontalDivider(Modifier.weight(1f),color=MaterialTheme.colorScheme.outline.copy(alpha=.5f))
        }
    }
    private val assistantStore by lazy{AssistantStore(applicationContext)}
    private val assistantEngine=AssistantEngine()
    private val assistantPrivateWorker=Executors.newSingleThreadExecutor()
    private var privateAssistantCall:AssistantCancellation?=null
    private var assistantForeground by mutableStateOf(false)
    private var assistantPrivateBusy by mutableStateOf(false)
    private var assistantStage by mutableStateOf("")
    private var assistantPrivateStatus by mutableStateOf("")
    private var assistantPrivateDraft by mutableStateOf("")
    private var assistantChat by mutableStateOf<List<AssistantMessage>>(emptyList())
    private var assistantThreads by mutableStateOf<List<AssistantThread>>(emptyList())
    private var assistantThreadId by mutableLongStateOf(0L)
    private var assistantTotalCount by mutableIntStateOf(0)
    private var assistantWindowLimit=100
    private val assistantDrafts=mutableMapOf<Long,String>()
    private val assistantProposals=mutableMapOf<Long,MemoryChange>()
    private var assistantMemories by mutableStateOf<List<AssistantMemory>>(emptyList())
    private var assistantProposal by mutableStateOf<MemoryChange?>(null)
    private var assistantLoaded=false
    private var assistantReadHistory by mutableStateOf(false)
    private var assistantMemoryDialog by mutableStateOf(false)
    private var assistantEditMemory by mutableStateOf<MemoryChange?>(null)
    private fun assistantAvailable()=assistantForeground&&cloud&&networkConnected&&api.key.isNotBlank()
    private fun loadAssistant(){
        if(assistantLoaded)return
        runCatching{
            assistantMemories=assistantStore.memories()
            assistantThreads=assistantStore.threads()
            val saved=assistantStore.selectedThread()
            val id=if(saved==0L||assistantThreads.any{it.id==saved})saved?:0L else assistantThreads.firstOrNull()?.id?:0L
            assistantChat=if(id==0L)emptyList() else assistantStore.chat(id)
            assistantTotalCount=if(id==0L)0 else assistantStore.messageCount(id)
            assistantThreadId=id
            assistantLoaded=true
        }.onFailure{assistantPrivateStatus="本地助手数据库不可用"}
    }
    private fun cancelPrivateAssistant(){
        privateAssistantCall?.cancel();privateAssistantCall=null;assistantPrivateBusy=false;assistantStage=""
    }
    private fun switchAssistantThread(id:Long):Boolean{
        loadAssistant()
        if(!assistantLoaded)return false
        if(id==assistantThreadId)return true
        return runCatching{
            check(id==0L||assistantThreads.any{it.id==id})
            val messages=if(id==0L)emptyList() else assistantStore.chat(id)
            val count=if(id==0L)0 else assistantStore.messageCount(id)
            cancelPrivateAssistant()
            if(assistantPrivateDraft.isNotBlank())assistantDrafts[assistantThreadId]=assistantPrivateDraft else assistantDrafts.remove(assistantThreadId)
            assistantProposal?.let{assistantProposals[assistantThreadId]=it}?:assistantProposals.remove(assistantThreadId)
            assistantThreadId=id;assistantWindowLimit=100;assistantChat=messages;assistantTotalCount=count
            assistantPrivateDraft=assistantDrafts.remove(id).orEmpty()
            assistantProposal=assistantProposals.remove(id)
            assistantPrivateStatus=""
            assistantStore.selectThread(id)
        }.onFailure{assistantPrivateStatus="无法打开对话"}.isSuccess
    }
    private fun startAssistantThread(){
        if(switchAssistantThread(0L)){assistantHistoryDialog=false;assistantOptions=false}
    }
    private fun renameAssistantThread(id:Long,title:String):Boolean=runCatching{
        assistantStore.renameThread(id,title)
        assistantThreads=assistantStore.threads()
    }.onFailure{assistantPrivateStatus="无法重命名对话"}.isSuccess
    private fun deleteAssistantThread(id:Long):Boolean=runCatching{
        if(id==assistantThreadId)cancelPrivateAssistant()
        assistantStore.deleteThread(id)
        assistantDrafts.remove(id);assistantProposals.remove(id)
        if(id==assistantThreadId){
            assistantThreadId=0;assistantChat=emptyList();assistantTotalCount=0;assistantWindowLimit=100
            assistantPrivateDraft="";assistantProposal=null;assistantPrivateStatus=""
            assistantStore.selectThread(0)
        }
        assistantThreads=assistantStore.threads()
    }.onFailure{assistantPrivateStatus="无法删除对话"}.isSuccess
    private fun loadEarlierAssistantChat():Boolean=runCatching{
        val nextLimit=(assistantWindowLimit+100).coerceAtMost(assistantTotalCount)
        val messages=assistantStore.chat(assistantThreadId,nextLimit)
        assistantWindowLimit=nextLimit;assistantChat=messages
    }.onFailure{assistantPrivateStatus="无法载入早期消息"}.isSuccess
    private fun appendAssistantChat(m:AssistantMessage):Boolean =
        runCatching{
            if(assistantThreadId==0L){
                val id=assistantStore.createThread(m)
                assistantThreadId=id;assistantStore.selectThread(id);assistantDrafts.remove(0L)
            }else assistantStore.append(assistantThreadId,m)
            assistantChat=assistantStore.chat(assistantThreadId,assistantWindowLimit)
            assistantTotalCount=assistantStore.messageCount(assistantThreadId)
            assistantThreads=assistantStore.threads()
        }.onFailure{assistantPrivateStatus="无法保存助手会话"}.isSuccess
    private fun sendAssistantChat(){
        val text=assistantPrivateDraft.trim().take(4000)
        if(text.isBlank()||assistantPrivateBusy||assistantProposal!=null||!assistantAvailable())return
        loadAssistant()
        if(!assistantLoaded||!appendAssistantChat(AssistantMessage(true,text)))return
        assistantPrivateDraft=""
        requestAssistantReply()
    }
    private fun requestAssistantReply(){
        if(assistantPrivateBusy||assistantProposal!=null||!assistantAvailable()||assistantChat.lastOrNull()?.user!=true)return
        assistantPrivateStatus="";assistantPrivateBusy=true;assistantStage="正在连接助手"
        val threadId=assistantThreadId
        val config=api;val chat=recentAssistantChat(assistantChat);val memories=assistantMemories;val history=if(assistantReadHistory)sessions else null
        val hasOlder=assistantTotalCount>chat.size
        val native=nativeLanguage;val partner=partnerLanguage
        val cancel=AssistantCancellation();privateAssistantCall=cancel
        assistantPrivateWorker.execute{
            val result=runCatching{assistantEngine.run(config,true,"",chat,memories,history,native,partner,"",cancel,
                olderLookup=if(hasOlder){{query,offset->assistantStore.searchOlderChat(threadId,chat.size,query,offset,cancel::check)}} else null){stage->
                runOnUiThread{if(privateAssistantCall===cancel)assistantStage=stage}
            }}
            runOnUiThread{
                if(privateAssistantCall!==cancel)return@runOnUiThread
                privateAssistantCall=null;assistantPrivateBusy=false;assistantStage=""
                if(page!="assistant"||assistantThreadId!=threadId||!assistantAvailable()||api!=config)return@runOnUiThread
                result.onSuccess{
                    if(it.text.isNotBlank())appendAssistantChat(AssistantMessage(false,it.text))
                    else if(it.change==null){assistantPrivateStatus="未收到回复"}
                    assistantProposal=it.change
                }.onFailure{assistantPrivateStatus="未能连接助手，请检查网络或 API 配置。"}
            }
        }
    }
    private fun applyAssistantMemoryId(change:MemoryChange):Long?{
        val id=runCatching{assistantStore.apply(change)}.getOrNull()
        if(id!=null){
            assistantMemories=assistantStore.memories()
        }else assistantPrivateStatus="记忆未保存：内容无效、容量不足或版本已变化"
        return id
    }
    private fun applyAssistantMemory(change:MemoryChange):Boolean=applyAssistantMemoryId(change)!=null
    private var captureStarted by mutableLongStateOf(0L)
    @Composable private fun CaptureTime(){
        var elapsed by remember(captureStarted,captureAccumulated,recording){mutableLongStateOf(captureAccumulated/1000)}
        LaunchedEffect(captureStarted,captureAccumulated,recording,finishing){
            while(recording&&!finishing){
                elapsed=(captureAccumulated+android.os.SystemClock.elapsedRealtime()-captureStarted)/1000
                delay(500)
            }
        }
        Text(String.format(Locale.ROOT,"%02d:%02d",elapsed/60,elapsed%60),fontSize=12.sp,lineHeight=17.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
    }
    private data class PairChange(val native:String,val partner:String)
    private var pendingPairChange by mutableStateOf<PairChange?>(null)
    private var queuedPairChange:PairChange?=null
    private fun canChangePair()=!recording&&!finishing&&pending==0&&!photoBusy
    private fun setPair(native:String,partner:String){
        if(native==partner||native !in setOf("zh","ru","en")||partner !in setOf("zh","ru","en"))return
        if(native==nativeLanguage&&partner==partnerLanguage)return
        if(recording&&!finishing&&!photoBusy){
            pendingPairChange=PairChange(native,partner)
            return
        }
        if(!canChangePair())return
        applyPair(native,partner)
    }
    private fun applyPair(native:String,partner:String){
        nativeLanguage=native;partnerLanguage=partner
        archive.setNativeLanguage(native);archive.setPartnerLanguage(partner)
    }
    @Composable private fun PairChangeDialog(change:PairChange){
        AlertDialog(onDismissRequest={pendingPairChange=null},title={Text("切换对话语言")},
            text={Text("将暂停录音并完成正在处理的语句，然后切换为 "+languageName(change.native)+" / "+languageName(change.partner)+"。已有对话记录保留。")},
            confirmButton={TextButton(onClick={
                pendingPairChange=null
                if(recording&&!finishing&&!photoBusy){queuedPairChange=change;pauseCapture()}
                else if(canChangePair())applyPair(change.native,change.partner)
            }){Text("暂停并切换")}},dismissButton={TextButton(onClick={pendingPairChange=null}){Text("取消")}})
    }
    @Composable private fun ConversationLanguages(){
        val scheme=MaterialTheme.colorScheme
        val enabled=!finishing&&!photoBusy&&(recording||pending==0)
        @Composable fun choice(left:Boolean){
            var open by remember{mutableStateOf(false)}
            val currentCode=if(left)nativeLanguage else partnerLanguage
            Box{
                Row(Modifier.heightIn(min=48.dp).clip(RoundedCornerShape(8.dp)).clickable(enabled=enabled){open=true}.padding(horizontal=8.dp),
                    verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    Text(if(currentCode=="zh")"中文" else languageName(currentCode),fontSize=16.sp,fontWeight=FontWeight.Medium,
                        color=if(enabled)scheme.onSurface else scheme.onSurfaceVariant)
                    NavGlyph("down",if(enabled)scheme.primary else scheme.onSurfaceVariant.copy(alpha=.45f),Modifier.size(14.dp))
                }
                DropdownMenu(expanded=open&&enabled,onDismissRequest={open=false}){
                    listOf("zh","ru","en").forEach{code->
                        DropdownMenuItem(text={Text(languageName(code))},trailingIcon={if(currentCode==code)Text("✓",color=scheme.primary)},onClick={
                            open=false
                            when{
                                currentCode==code->Unit
                                code==nativeLanguage||code==partnerLanguage->setPair(partnerLanguage,nativeLanguage)
                                left->setPair(code,partnerLanguage)
                                else->setPair(nativeLanguage,code)
                            }
                        })
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Box(Modifier.weight(1f),contentAlignment=Alignment.Center){choice(true)}
            IconButton(onClick={setPair(partnerLanguage,nativeLanguage)},enabled=enabled,modifier=Modifier.size(44.dp)){
                NavGlyph("swap",if(enabled)scheme.primary else scheme.onSurfaceVariant,Modifier.size(21.dp).semantics{contentDescription="交换母语和对话语言"})
            }
            Box(Modifier.weight(1f),contentAlignment=Alignment.Center){choice(false)}
        }
    }
    private var assistantOptions by mutableStateOf(false)
    private var assistantHistoryDialog by mutableStateOf(false)
    @Composable private fun AssistantPage(){
        LaunchedEffect(Unit){loadAssistant()}
        key(assistantThreadId){AssistantThreadPage()}
        if(assistantHistoryDialog)AssistantHistoryDialog()
    }
    @Composable private fun AssistantThreadPage(){
        val scheme=MaterialTheme.colorScheme
        val chatList=rememberLazyListState()
        val entries=assistantChat
        val hasEarlier=assistantTotalCount>entries.size
        val scrollScope=rememberCoroutineScope()
        val keyboard=LocalSoftwareKeyboardController.current
        val focus=LocalFocusManager.current
        var follow by remember{mutableStateOf(true)}
        val dragging by chatList.interactionSource.collectIsDraggedAsState()
        LaunchedEffect(dragging,chatList.canScrollForward){
            if(dragging)follow=!chatList.canScrollForward
            else if(!chatList.canScrollForward)follow=true
        }
        val showRetry=!assistantPrivateBusy&&assistantProposal==null&&entries.lastOrNull()?.user==true
        val hasStatus=assistantPrivateBusy||assistantPrivateStatus.isNotBlank()||showRetry
        val itemCount=entries.size+(if(hasEarlier)1 else 0)+(if(assistantProposal!=null)1 else 0)+(if(hasStatus)1 else 0)
        LaunchedEffect(entries,assistantProposal,hasStatus,follow){
            if(follow&&itemCount>0)chatList.scrollToItem(itemCount-1)
        }
        fun submit(){follow=true;focus.clearFocus();keyboard?.hide();sendAssistantChat()}
        Column(Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(6.dp)){
            assistantThreads.firstOrNull{it.id==assistantThreadId}?.let{thread->
                Row(Modifier.fillMaxWidth().clickable{assistantHistoryDialog=true}.padding(vertical=5.dp),verticalAlignment=Alignment.CenterVertically){
                    Text(thread.title,fontSize=13.sp,lineHeight=19.sp,color=scheme.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis,modifier=Modifier.weight(1f))
                    NavGlyph("down",scheme.onSurfaceVariant,Modifier.size(15.dp))
                }
            }
            Box(Modifier.weight(1f).fillMaxWidth()){
                if(entries.isEmpty()&&assistantProposal==null&&!hasStatus){
                    Column(Modifier.align(Alignment.Center).fillMaxWidth().padding(horizontal=4.dp).verticalScroll(rememberScrollState()),
                        verticalArrangement=Arrangement.spacedBy(12.dp)){
                        TabGlyph("assistant",scheme.primary,Modifier.size(30.dp))
                        Text("今天想聊些什么？",fontSize=23.sp,lineHeight=32.sp,fontWeight=FontWeight.Medium)
                        Text("准备交流、回顾对话，或管理你的记忆。请求将发送至已配置的 API。",fontSize=14.sp,lineHeight=22.sp,color=scheme.onSurfaceVariant)
                        Spacer(Modifier.height(4.dp))
                        listOf("回顾最近的对话" to "帮我回顾最近一次传译记录。",
                            "准备一次俄语交流" to "帮我准备一次俄语交流，我想先说明具体场景。",
                            "查看我的记忆" to "你记得关于我的哪些信息？").forEach{(label,prompt)->
                            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable{assistantPrivateDraft=prompt}
                                .padding(vertical=10.dp,horizontal=2.dp),verticalAlignment=Alignment.CenterVertically){
                                Text(label,fontSize=15.sp,modifier=Modifier.weight(1f))
                                NavGlyph("up_send",scheme.onSurfaceVariant,Modifier.size(18.dp).rotate(45f))
                            }
                            HorizontalDivider(color=scheme.outline.copy(alpha=.4f))
                        }
                    }
                }else{
                    LazyColumn(Modifier.fillMaxSize(),state=chatList,verticalArrangement=Arrangement.spacedBy(16.dp),
                        contentPadding=PaddingValues(top=12.dp,bottom=22.dp)){
                        if(hasEarlier)item(key="earlier-messages"){
                            Box(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center){
                                TextButton(onClick={
                                    follow=false
                                    val oldSize=entries.size
                                    if(loadEarlierAssistantChat()){
                                        val position=(assistantChat.size-oldSize+(if(assistantTotalCount>assistantChat.size)1 else 0)).coerceAtLeast(0)
                                        scrollScope.launch{chatList.scrollToItem(position)}
                                    }
                                }){Text("载入更早的消息",fontSize=13.sp)}
                            }
                        }
                        itemsIndexed(entries){index,m->
                            if(m.user){
                                BoxWithConstraints(Modifier.fillMaxWidth()){
                                    Surface(Modifier.align(Alignment.CenterEnd).widthIn(max=minOf(maxWidth*.86f,520.dp)),shape=RoundedCornerShape(18.dp,18.dp,5.dp,18.dp),color=scheme.surfaceVariant){
                                        SelectionContainer{Text(m.text,Modifier.padding(horizontal=14.dp,vertical=11.dp),fontSize=16.sp,lineHeight=24.sp)}
                                    }
                                }
                            }else{
                                Column(Modifier.fillMaxWidth().padding(top=2.dp,bottom=4.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                                    AssistantReplyText(m.text,onCopy={copyText(it)})
                                    var copied by remember(index,m.text){mutableStateOf(false)}
                                    LaunchedEffect(copied){if(copied){delay(1500);copied=false}}
                                    Row(verticalAlignment=Alignment.CenterVertically){
                                        IconButton(onClick={copyText(m.text);copied=true},modifier=Modifier.size(36.dp)){
                                            NavGlyph(if(copied)"check" else "copy",if(copied)scheme.primary else scheme.onSurfaceVariant,Modifier.size(18.dp).semantics{contentDescription=if(copied)"已复制" else "复制回复"})
                                        }
                                    }
                                }
                            }
                        }
                        assistantProposal?.let{change->
                            item(key="memory-proposal"){
                                val prior=assistantMemories.find{it.id==change.id}
                                Surface(shape=RoundedCornerShape(14.dp),color=scheme.surfaceVariant,modifier=Modifier.fillMaxWidth()){
                                    Column(Modifier.padding(14.dp),verticalArrangement=Arrangement.spacedBy(9.dp)){
                                        Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                                            NavGlyph("terms",scheme.primary,Modifier.size(19.dp))
                                            Text(when(change.action){"delete"->"删除记忆";"update"->"更新记忆";else->"保存记忆"},fontSize=15.sp,fontWeight=FontWeight.Medium)
                                            Spacer(Modifier.weight(1f))
                                            Text("待确认",fontSize=11.sp,color=scheme.onSurfaceVariant)
                                        }
                                        prior?.let{
                                            Text(it.title+"\n"+it.body,fontSize=13.sp,lineHeight=20.sp,color=scheme.onSurfaceVariant)
                                            if(change.action=="update")HorizontalDivider(color=scheme.outline.copy(alpha=.5f))
                                        }
                                        if(change.action!="delete"){
                                            Text(change.title,fontSize=15.sp,fontWeight=FontWeight.Medium)
                                            Text(change.body,fontSize=14.sp,lineHeight=22.sp)
                                        }
                                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End,verticalAlignment=Alignment.CenterVertically){
                                            TextButton(onClick={assistantProposal=null;appendAssistantChat(AssistantMessage(false,"记忆变更未采用。"))}){Text("取消")}
                                            TextButton(onClick={if(applyAssistantMemory(change)){assistantProposal=null;appendAssistantChat(AssistantMessage(false,"记忆变更已保存。"))}}){Text("确认")}
                                        }
                                    }
                                }
                            }
                        }
                        if(hasStatus)item(key="request-status"){
                            Row(Modifier.fillMaxWidth().padding(vertical=6.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                                if(assistantPrivateBusy)CircularProgressIndicator(Modifier.size(15.dp),strokeWidth=1.7.dp,color=scheme.primary)
                                Text(if(assistantPrivateBusy)assistantStage.ifBlank{"正在生成回复"} else assistantPrivateStatus.ifBlank{"回复尚未完成"},
                                    fontSize=13.sp,lineHeight=20.sp,color=if(assistantPrivateStatus.isNotBlank())scheme.error else scheme.onSurfaceVariant,modifier=Modifier.weight(1f))
                                if(showRetry)TextButton(onClick={follow=true;requestAssistantReply()},enabled=assistantAvailable()){Text("重试")}
                            }
                        }
                    }
                    androidx.compose.animation.AnimatedVisibility(visible=chatList.canScrollForward&&!follow,modifier=Modifier.align(Alignment.BottomCenter).padding(bottom=8.dp),enter=fadeIn(),exit=fadeOut()){
                        Surface(shape=androidx.compose.foundation.shape.CircleShape,shadowElevation=2.dp,color=scheme.surface,border=BorderStroke(.5.dp,scheme.outline)){
                            IconButton(onClick={follow=true},modifier=Modifier.size(40.dp)){
                                NavGlyph("down",scheme.onSurfaceVariant,Modifier.size(20.dp).semantics{contentDescription="回到最新消息"})
                            }
                        }
                    }
                }
            }
            if(!assistantAvailable()){
                Text(if(api.key.isBlank())"请先配置 API" else if(!cloud)"已切换为本地模式" else "网络不可用",
                    fontSize=12.sp,color=scheme.onSurfaceVariant,modifier=Modifier.padding(start=4.dp))
            }
            val canSend=assistantAvailable()&&assistantPrivateDraft.isNotBlank()&&assistantProposal==null
            Surface(shape=RoundedCornerShape(23.dp),color=scheme.surfaceVariant,modifier=Modifier.fillMaxWidth()){
                Row(Modifier.fillMaxWidth().padding(start=15.dp,end=7.dp,top=7.dp,bottom=7.dp),verticalAlignment=Alignment.CenterVertically){
                    BasicTextField(assistantPrivateDraft,{assistantPrivateDraft=it.take(4000)},modifier=Modifier.weight(1f).heightIn(min=38.dp).padding(end=8.dp)
                        .semantics{contentDescription="与助手交流"},textStyle=TextStyle(fontSize=16.sp,lineHeight=24.sp,color=scheme.onSurface),
                        cursorBrush=SolidColor(scheme.primary),maxLines=5,decorationBox={inner->
                            Box(Modifier.fillMaxWidth().heightIn(min=38.dp).padding(vertical=7.dp),contentAlignment=Alignment.CenterStart){
                                if(assistantPrivateDraft.isEmpty())Text("给助手发消息",fontSize=16.sp,lineHeight=24.sp,color=scheme.onSurfaceVariant)
                                inner()
                            }
                        })
                    val actionable=assistantPrivateBusy||canSend
                    Box(Modifier.size(38.dp).clip(androidx.compose.foundation.shape.CircleShape)
                        .background(if(actionable)scheme.primary else scheme.outline.copy(alpha=.65f))
                        .clickable(enabled=actionable,role=androidx.compose.ui.semantics.Role.Button){
                            if(assistantPrivateBusy)cancelPrivateAssistant() else submit()
                        }.semantics{contentDescription=if(assistantPrivateBusy)"停止请求" else "发送"},contentAlignment=Alignment.Center){
                        NavGlyph(if(assistantPrivateBusy)"stop" else "up_send",if(actionable)scheme.onPrimary else scheme.onSurfaceVariant,Modifier.size(21.dp))
                    }
                }
            }
            Row(Modifier.fillMaxWidth().padding(start=4.dp,end=4.dp,bottom=4.dp),verticalAlignment=Alignment.CenterVertically){
                Text("传译记录 "+if(assistantReadHistory)"已授权" else "未授权",fontSize=11.sp,color=scheme.onSurfaceVariant,
                    modifier=Modifier.clickable{assistantOptions=true})
                Spacer(Modifier.weight(1f))
                Text("AI 回复请核实",fontSize=11.sp,color=scheme.onSurfaceVariant)
            }
        }
        if(assistantOptions)AlertDialog(onDismissRequest={assistantOptions=false},title={Text("助手选项")},text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                SettingsRow("共享记忆",value="${assistantMemories.size} 条",onClick={assistantOptions=false;assistantMemoryDialog=true})
                SettingsDivider()
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Text("允许检索传译记录",modifier=Modifier.weight(1f),fontSize=14.sp)
                    Switch(assistantReadHistory,{assistantReadHistory=it;cancelPrivateAssistant()})
                }
                Text("每个私人对话独立保存在本机。请求仅发送当前对话的有限上下文，按需检索更早消息；已确认的记忆在所有对话间共享。获准读取的传译摘录及相关记忆可能发送至已配置的 API。",fontSize=12.sp,lineHeight=18.sp,color=scheme.onSurfaceVariant)
                SettingsDivider()
                SettingsRow("API 与应用设置",onClick={assistantOptions=false;previousPage="assistant";navigate("settings")})
            }
        },confirmButton={TextButton(onClick={assistantOptions=false}){Text("完成")}})
        if(assistantMemoryDialog){
            var search by remember{mutableStateOf("")}
            AlertDialog(onDismissRequest={assistantMemoryDialog=false},title={Text("助手记忆")},text={
                Column(Modifier.heightIn(max=440.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    OutlinedTextField(search,{search=it},placeholder={Text("搜索记忆")},singleLine=true)
                    TextButton(onClick={assistantEditMemory=MemoryChange("create")}){Text("添加记忆")}
                    assistantMemories.filter{search.isBlank()||it.title.contains(search,true)||it.body.contains(search,true)}.forEach{m->
                        HorizontalDivider()
                        Text(m.kind+"　"+m.title,fontWeight=FontWeight.Medium)
                        Text(m.body,fontSize=13.sp)
                        Text(m.source+"  v"+m.revision,fontSize=11.sp,color=scheme.onSurfaceVariant)
                        Row{
                            TextButton(onClick={assistantEditMemory=MemoryChange("update",m.id,m.revision,m.kind,m.title,m.body,"用户手动修正")}){Text("编辑")}
                            TextButton(onClick={assistantEditMemory=MemoryChange("delete",m.id,m.revision,m.kind,m.title,m.body)}){Text("删除")}
                        }
                    }
                }
            },confirmButton={TextButton(onClick={assistantMemoryDialog=false}){Text("完成")}})
        }
        assistantEditMemory?.let{change->
            var title by remember(change){mutableStateOf(change.title)}
            var body by remember(change){mutableStateOf(change.body)}
            var kind by remember(change){mutableStateOf(change.kind)}
            AlertDialog(onDismissRequest={assistantEditMemory=null},title={Text(if(change.action=="delete")"删除记忆？" else "编辑记忆")},text={
                Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                    if(change.action=="delete")Text(change.title+"\n删除此记忆不会删除原始私人会话及传译记录。")
                    else{
                        Row{for(k in listOf("背景","事件","事项"))TextButton(onClick={kind=k}){Text(k,color=if(kind==k)scheme.primary else scheme.onSurfaceVariant)}}
                        OutlinedTextField(title,{title=it.take(100)},label={Text("标题")})
                        OutlinedTextField(body,{body=it.take(2000)},label={Text("内容")},minLines=3,maxLines=5)
                    }
                }
            },confirmButton={TextButton(enabled=change.action=="delete"||title.isNotBlank()&&body.isNotBlank(),onClick={
                cancelPrivateAssistant();assistantProposal=null
                if(applyAssistantMemory(change.copy(title=title,body=body,kind=kind,source="用户手动编辑")))assistantEditMemory=null
            }){Text("确认")}},dismissButton={TextButton(onClick={assistantEditMemory=null}){Text("取消")}})
        }
    }

    @Composable private fun AssistantHistoryDialog(){
        val scheme=MaterialTheme.colorScheme
        var query by remember{mutableStateOf("")}
        var rename by remember{mutableStateOf<AssistantThread?>(null)}
        var delete by remember{mutableStateOf<AssistantThread?>(null)}
        var failure by remember{mutableStateOf("")}
        val matches=remember(query,assistantThreads){assistantThreads.filter{query.isBlank()||it.title.contains(query.trim(),true)}}
        Dialog(onDismissRequest={assistantHistoryDialog=false},properties=DialogProperties(usePlatformDefaultWidth=false)){
            Surface(Modifier.fillMaxSize(),color=scheme.background){
                Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal=20.dp)){
                    Row(Modifier.fillMaxWidth().padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                        IconButton(onClick={assistantHistoryDialog=false},modifier=Modifier.size(44.dp)){
                            NavGlyph("back",scheme.onSurfaceVariant,Modifier.size(22.dp).semantics{contentDescription="返回"})
                        }
                        Text("历史对话",fontSize=23.sp,fontWeight=FontWeight.Medium,modifier=Modifier.weight(1f))
                        IconButton(onClick={startAssistantThread()},modifier=Modifier.size(44.dp)){
                            NavGlyph("new_chat",scheme.primary,Modifier.size(22.dp).semantics{contentDescription="新建对话"})
                        }
                    }
                    Surface(shape=RoundedCornerShape(12.dp),color=scheme.surfaceVariant,modifier=Modifier.fillMaxWidth()){
                        Row(Modifier.heightIn(min=44.dp).padding(horizontal=13.dp),verticalAlignment=Alignment.CenterVertically){
                            Canvas(Modifier.size(17.dp)){
                                drawCircle(scheme.onSurfaceVariant,size.width*.30f,center=Offset(size.width*.40f,size.height*.40f),style=Stroke(1.6.dp.toPx()))
                                drawLine(scheme.onSurfaceVariant,Offset(size.width*.63f,size.height*.63f),Offset(size.width*.90f,size.height*.90f),1.6.dp.toPx(),StrokeCap.Round)
                            }
                            Spacer(Modifier.width(9.dp))
                            BasicTextField(query,{query=it.take(100)},modifier=Modifier.weight(1f),singleLine=true,
                                textStyle=TextStyle(fontSize=15.sp,lineHeight=21.sp,color=scheme.onSurface),cursorBrush=SolidColor(scheme.primary),
                                decorationBox={inner->Box{if(query.isEmpty())Text("搜索对话标题",fontSize=15.sp,color=scheme.onSurfaceVariant);inner()}})
                            if(query.isNotBlank())IconButton(onClick={query=""},modifier=Modifier.size(34.dp)){NavGlyph("close",scheme.onSurfaceVariant,Modifier.size(18.dp))}
                        }
                    }
                    if(failure.isNotBlank())Text(failure,fontSize=13.sp,color=scheme.error,modifier=Modifier.padding(top=8.dp))
                    Spacer(Modifier.height(14.dp))
                    if(matches.isEmpty()){
                        Box(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                            Text(if(assistantThreads.isEmpty())"还没有历史对话" else "没有匹配的对话",fontSize=14.sp,color=scheme.onSurfaceVariant)
                        }
                    }else{
                        LazyColumn(Modifier.weight(1f).fillMaxWidth(),contentPadding=PaddingValues(bottom=12.dp)){
                            itemsIndexed(matches,key={_,thread->thread.id}){_,thread->
                                var menu by remember{mutableStateOf(false)}
                                val selected=thread.id==assistantThreadId
                                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                                    .background(if(selected)scheme.surfaceVariant else Color.Transparent),
                                    verticalAlignment=Alignment.CenterVertically){
                                    Column(Modifier.weight(1f).clickable{
                                        if(switchAssistantThread(thread.id))assistantHistoryDialog=false else failure="无法打开对话"
                                    }.padding(horizontal=12.dp,vertical=13.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
                                        Text(thread.title,fontSize=16.sp,lineHeight=22.sp,fontWeight=if(selected)FontWeight.Medium else FontWeight.Normal,
                                            color=if(selected)scheme.primary else scheme.onSurface,maxLines=2,overflow=TextOverflow.Ellipsis)
                                        Text(java.text.SimpleDateFormat("yyyy.MM.dd HH:mm",Locale.ROOT).format(java.util.Date(thread.updated)),
                                            fontSize=11.sp,lineHeight=16.sp,color=scheme.onSurfaceVariant)
                                    }
                                    Box{
                                        IconButton(onClick={menu=true},modifier=Modifier.size(42.dp)){
                                            NavGlyph("more",scheme.onSurfaceVariant,Modifier.size(20.dp).semantics{contentDescription="对话选项"})
                                        }
                                        DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                                            DropdownMenuItem(text={Text("重命名")},onClick={menu=false;rename=thread})
                                            DropdownMenuItem(text={Text("删除",color=scheme.error)},onClick={menu=false;delete=thread})
                                        }
                                    }
                                }
                            }
                        }
                    }
                    HorizontalDivider(color=scheme.outline.copy(alpha=.45f),thickness=.5.dp)
                    Row(Modifier.fillMaxWidth().clickable{
                        assistantHistoryDialog=false;assistantMemoryDialog=true
                    }.heightIn(min=52.dp).padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
                        NavGlyph("terms",scheme.onSurfaceVariant,Modifier.size(22.dp))
                        Text("共享记忆",fontSize=15.sp,modifier=Modifier.weight(1f))
                        Text("${assistantMemories.size} 条",fontSize=12.sp,color=scheme.onSurfaceVariant)
                        NavGlyph("back",scheme.onSurfaceVariant,Modifier.size(15.dp).rotate(180f))
                    }
                }
            }
        }
        rename?.let{thread->
            var name by remember(thread.id){mutableStateOf(thread.title)}
            AlertDialog(onDismissRequest={rename=null},title={Text("重命名对话")},text={
                OutlinedTextField(name,{name=it.take(48)},singleLine=true,label={Text("对话标题")})
            },confirmButton={TextButton(enabled=name.isNotBlank(),onClick={
                if(renameAssistantThread(thread.id,name))rename=null else failure="无法重命名对话"
            }){Text("保存")}},dismissButton={TextButton(onClick={rename=null}){Text("取消")}})
        }
        delete?.let{thread->
            AlertDialog(onDismissRequest={delete=null},title={Text("删除对话？")},
                text={Text("将删除「"+thread.title+"」的全部私人聊天记录。共享记忆和其他对话不会被删除。")},
                confirmButton={TextButton(onClick={
                    if(deleteAssistantThread(thread.id))delete=null else failure="无法删除对话"
                }){Text("删除",color=scheme.error)}},dismissButton={TextButton(onClick={delete=null}){Text("取消")}})
        }
    }

    @Composable private fun LivePage(compact:Boolean){
        val sessionId=current?.time?:0L
        val items=current?.items.orEmpty()
        val draft=partial
        val list=rememberLazyListState()
        var following by remember{mutableStateOf(true)}
        val total=items.size+1
        val dragging by list.interactionSource.collectIsDraggedAsState()
        LaunchedEffect(dragging,list.canScrollForward){
            if(dragging)following=!list.canScrollForward
            else if(!list.canScrollForward)following=true
        }
        LaunchedEffect(items.size,draft?.text,pending){
            if(following)list.scrollToItem(total-1)
        }
        val scheme=MaterialTheme.colorScheme
        var typing by remember{mutableStateOf(false)}
        val keyboard=LocalSoftwareKeyboardController.current
        val focusManager=LocalFocusManager.current
        fun closeInput(){typing=false;focusManager.clearFocus();keyboard?.hide()}
        BackHandler(typing){closeInput()}
        Column(Modifier.fillMaxSize()){
            if(!typing)ConversationLanguages()
            LaunchedEffect(following){if(following)list.scrollToItem(total-1)}
            if(captureWarning.isNotBlank())Text(captureWarning,fontSize=13.sp,color=scheme.error)
            if(!recording&&!finishing&&captureStatus !in listOf("就绪","会话已结束","已暂停"))Text(captureStatus,fontSize=14.sp,color=scheme.error)
            Box(Modifier.weight(1f).fillMaxWidth()){
                if(items.isEmpty()&&draft?.text.isNullOrBlank()&&!typing){
                    Text(if(finishing)"正在处理…" else if(recording)"正在聆听…" else if(pausedSession!=null)"对话已暂停" else "暂无对话",modifier=Modifier.align(Alignment.Center),fontSize=14.sp,color=scheme.onSurfaceVariant)
                }
                LazyColumn(state=list,modifier=Modifier.fillMaxSize(),contentPadding=PaddingValues(vertical=12.dp)){
                    itemsIndexed(items,key={i,_->i}){i,s->
                        CaptionPair(s,sessionId,i,flipTranslation=invertedTranslation)
                    }
                    item(key="tail"){
                        if(draft!=null&&draft.text.isNotBlank()){
                            PartialCaption(draft.text,draft.language)
                        }
                    }
                }
                if(!following)TextButton(onClick={following=true},modifier=Modifier.align(Alignment.BottomEnd)){Text("回到最新")}
            }
            if(!typing&&!compact&&!recording&&!finishing&&pausedSession==null){
                current?.takeIf{it.items.isNotEmpty()&&sessions.any{saved->saved.time==it.time}}?.let{session->
                    TextButton(onClick={viewed=session.time;navigate("detail")},modifier=Modifier.align(Alignment.End)){
                        Text("查看记录",fontSize=13.sp)
                    }
                }
            }
            if(typing){
                QuickInputBar(onSent={following=true;closeInput()},onClose={closeInput()})
            }else{
                ConversationControls(compact,onKeyboard={typing=true})
            }
        }
    }
    @Composable private fun ConversationControls(compact:Boolean,onKeyboard:()->Unit){
        val scheme=MaterialTheme.colorScheme
        val paused=pausedSession!=null
        val running=recording&&!finishing
        val canToggle=!finishing&&(running||pending==0)
        Surface(color=scheme.surfaceVariant,shape=RoundedCornerShape(16.dp),modifier=Modifier.fillMaxWidth().padding(bottom=if(compact)4.dp else 8.dp)){
            Column(Modifier.fillMaxWidth()){
                // Full-width keyboard entry, with a centered glyph and a large touch target.
                Box(Modifier.fillMaxWidth().heightIn(min=44.dp).clickable(enabled=!finishing,role=androidx.compose.ui.semantics.Role.Button,onClick=onKeyboard)
                    .semantics{contentDescription="快速输入"},contentAlignment=Alignment.Center){
                    NavGlyph("remote",scheme.onSurfaceVariant,Modifier.size(24.dp))
                }
                HorizontalDivider(Modifier.padding(horizontal=12.dp),color=scheme.outline.copy(alpha=.65f),thickness=.5.dp)
                Column(Modifier.padding(start=14.dp,end=14.dp,top=6.dp,bottom=if(compact)4.dp else 8.dp)){
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Text(when{finishing->"正在处理";running->"对话中";paused->"已暂停";else->"就绪"},fontSize=12.sp,lineHeight=17.sp,
                            color=scheme.onSurfaceVariant,modifier=Modifier.weight(1f))
                        CaptureTime()
                    }
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        Box(Modifier.weight(1f),contentAlignment=Alignment.Center){
                            IconToggleButton(checked=autoSpeak,onCheckedChange={enabled->
                                if(!enabled){autoSpeak=false;tts?.stop();localSpeech.stop()}
                                else if(ttsReady||localSpeech.available(nativeLanguage)||localSpeech.available(partnerLanguage))autoSpeak=true
                                else ttsNotice="未安装可用语音包。"
                            },modifier=Modifier.semantics{contentDescription="自动朗读"}){
                                NavGlyph("speaker",if(autoSpeak)scheme.primary else scheme.onSurfaceVariant,Modifier.size(24.dp))
                            }
                        }
                        Box(Modifier.size(if(compact)48.dp else 58.dp).clip(androidx.compose.foundation.shape.CircleShape)
                            .background(if(canToggle)scheme.primary else scheme.onSurfaceVariant.copy(alpha=.35f))
                            .clickable(enabled=canToggle,role=androidx.compose.ui.semantics.Role.Button){
                                if(running)pauseCapture()
                                else if(checkSelfPermission(Manifest.permission.RECORD_AUDIO)==PackageManager.PERMISSION_GRANTED)startCapture()
                                else permission.launch(Manifest.permission.RECORD_AUDIO)
                            }.semantics{contentDescription=if(running)"暂停对话" else if(paused)"继续对话" else "开始对话"},contentAlignment=Alignment.Center){
                            if(finishing)CircularProgressIndicator(Modifier.size(22.dp),strokeWidth=2.dp,color=scheme.onPrimary)
                            else NavGlyph(if(running)"pause" else "play",scheme.onPrimary,Modifier.size(if(compact)24.dp else 28.dp))
                        }
                        Box(Modifier.weight(1f),contentAlignment=Alignment.Center){RecognitionOptions()}
                    }
                }
            }
        }
    }
    @Composable private fun RecognitionOptions(){
        val scheme=MaterialTheme.colorScheme
        var open by remember{mutableStateOf(false)}
        val mode=when{chineseRecognition->"中文优先";mixedRecognition->"中英俄混合";russianStreaming->"俄语实时";else->"自动识别"}
        Box{
            IconButton(onClick={open=true},enabled=!finishing){
                NavGlyph("tune",scheme.onSurfaceVariant,Modifier.size(24.dp).semantics{contentDescription="对话选项"})
            }
            DropdownMenu(expanded=open,onDismissRequest={open=false}){
                listOf("自动识别","俄语实时","中文优先","中英俄混合").forEach{label->
                    DropdownMenuItem(text={Text(if(label=="中英俄混合")"中英俄混合（实验）" else label)},enabled=!recording&&!finishing,trailingIcon={if(mode==label)Text("✓",color=scheme.primary)},onClick={
                        russianStreaming=label=="俄语实时";chineseRecognition=label=="中文优先";mixedRecognition=label=="中英俄混合";open=false
                    })
                }
                if(recording||pausedSession!=null||quickOnlySession!=null){
                    HorizontalDivider()
                    DropdownMenuItem(text={Text("结束会话")},enabled=!finishing&&(recording||pending==0),onClick={open=false;endConversation()})
                }
            }
        }
    }
    @Composable private fun QuickInputBar(onSent:()->Unit,onClose:()->Unit){
        val scheme=MaterialTheme.colorScheme
        val focus=remember{FocusRequester()}
        val keyboard=LocalSoftwareKeyboardController.current
        LaunchedEffect(Unit){focus.requestFocus();keyboard?.show()}
        val canSend=!finishing&&quickInputText(quickDraft)!=null
        fun send(){if(sendQuickInput())onSent()}
        HorizontalDivider(color=scheme.outline)
        Row(Modifier.fillMaxWidth().heightIn(min=60.dp),verticalAlignment=Alignment.CenterVertically){
            IconButton(onClick=onClose){NavGlyph("close",scheme.onSurfaceVariant,Modifier.size(24.dp).semantics{contentDescription="收起输入"})}
            BasicTextField(value=quickDraft,onValueChange={if(it.length<=2000)quickDraft=it},
                modifier=Modifier.weight(1f).focusRequester(focus).padding(vertical=12.dp).semantics{contentDescription="快速输入文字"},
                singleLine=true,textStyle=TextStyle(color=scheme.onSurface,fontSize=17.sp),
                cursorBrush=SolidColor(scheme.primary),keyboardOptions=KeyboardOptions(imeAction=ImeAction.Send),
                keyboardActions=KeyboardActions(onSend={send()}),
                decorationBox={inner->Box{if(quickDraft.isEmpty())Text("快速输入",fontSize=17.sp,color=scheme.onSurfaceVariant);inner()}})
            IconButton(onClick={send()},enabled=canSend){
                NavGlyph("send",if(canSend)scheme.primary else scheme.onSurfaceVariant,Modifier.size(24.dp).semantics{contentDescription="发送并翻译"})
            }
        }
    }
    private fun sendQuickInput():Boolean{
        if(finishing)return false
        val raw=quickInputText(quickDraft)?:return false
        val lang=quickInputLanguage(raw,engine.detectText(raw)).ifBlank{return false}
        val now=System.currentTimeMillis()
        if((!recording&&current?.time!=quickOnlySession)||current==null){
            if(pending!=0)return false
            val id=maxOf(now,(sessions.maxOfOrNull{it.time}?:0L)+1L)
            current=Session("会话 "+java.text.SimpleDateFormat("MM-dd HH:mm",Locale.getDefault()).format(java.util.Date(id)),emptyList(),time=id)
            quickOnlySession=id
            captureAccumulated=0L
            playbackOrder.clear()
            captureStatus="就绪"
            captureWarning=""
        }
        val id=current?.time?:return false
        enqueue(raw,lang,id,api,cloud,now,now,typedInput=true)
        quickDraft=""
        return true
    }
    private fun startCapture() {
        if(finishing || !active.compareAndSet(false,true))return
        val previous=current
        val reuse=previous!=null&&quickOnlySession==previous.time
        if(!reuse&&pending!=0){active.set(false);return}
        val started=if(reuse)previous!!.time else maxOf(System.currentTimeMillis(),(sessions.maxOfOrNull{it.time}?:0L)+1L)
        if(!reuse)current=Session("会话 "+java.text.SimpleDateFormat("MM-dd HH:mm",Locale.getDefault()).format(java.util.Date(started)),emptyList(),time=started)
        CaptureService.stopRequested = { runOnUiThread { pauseRequested=false;stopCapture() } }
        try { startForegroundService(android.content.Intent(this,CaptureService::class.java)) }
        catch(e:Exception) { current=previous;active.set(false); CaptureService.stopRequested=null; captureStatus="无法启动录音服务：${e.message}"; return }
        quickOnlySession=null;pausedSession=null;pauseRequested=false
        if(!reuse){pending=0;playbackOrder.clear();captureAccumulated=0L}
        captureStarted=android.os.SystemClock.elapsedRealtime()
        recording=true; captureStatus="正在聆听";partial=null;partialGeneration=-1;captureWarning="";meterHistory=List(12){0f};finalizer=null
        val useNative=russianStreaming
        val useMixed=mixedRecognition
        val useChinese=chineseRecognition
        val nativeFailed=AtomicBoolean(false)
        val nativeJobs=AtomicInteger(0)
        val native=if(useNative)StreamingRussian(assets) else null
        Thread {
            var mic:AudioRecord?=null
            var vad:Vad?=null
            var error:String?=null
            try {
                val min=AudioRecord.getMinBufferSize(16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT)
                require(min>0)
                val input=AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,16000,AudioFormat.CHANNEL_IN_MONO,AudioFormat.ENCODING_PCM_16BIT,maxOf(min,6400))
                mic=input;check(input.state==AudioRecord.STATE_INITIALIZED);input.startRecording()
                val detector=Vad(assets,VadModelConfig(sileroVadModelConfig=SileroVadModelConfig(
                    model="asr/silero_vad.onnx",threshold=0.5f,minSilenceDuration=if(useMixed)0.38f else 0.55f,minSpeechDuration=0.25f,
                    windowSize=512,maxSpeechDuration=if(useMixed)5.0f else 8.0f),sampleRate=16000,numThreads=1,provider="cpu"))
                vad=detector
                val block=ShortArray(512)
                val origin=System.currentTimeMillis()
                val generation=AtomicInteger(0)
                val stabilizer=PreviewStabilizer()
                val preroll=ArrayDeque<FloatArray>()
                val previewBlocks=ArrayList<FloatArray>()
                var previewSamples=0
                var lastPreview=0
                var lastMeter=0L
                val eventAudio=FloatArray(32000)
                var eventCount=0
                var capturedSamples=0L
                var lastEvent=""
                var lastEventEnd=0L
                fun submitEvent(audio:FloatArray,from:Long,until:Long){
                    // Best effort: speech decoding always has priority.
                    if(!asrJobs.compareAndSet(0,1))return
                    recognition.execute{
                        try{
                            val label=soundDetector.classify(audio)
                            if(label!=null&&(label!=lastEvent||from-lastEventEnd>=2500L)){
                                lastEvent=label;lastEventEnd=until
                                runOnUiThread{appendSoundEvent(started,label,from,until)}
                            }else if(label!=null)lastEventEnd=until
                        }finally{asrJobs.decrementAndGet()}
                    }
                }
                var nativeEpoch=-1
                var nativeSamples=0
                val nativeBlocks=ArrayList<FloatArray>()
                fun submitNative(epoch:Int,begin:Boolean){
                    if(native==null||nativeFailed.get())return
                    if(nativeJobs.get()>=12){
                        nativeFailed.set(true)
                        runOnUiThread{captureWarning="流式识别积压，已切换滚动识别"}
                        return
                    }
                    val audio=FloatArray(nativeSamples);var offset=0
                    for(chunk in nativeBlocks){chunk.copyInto(audio,offset);offset+=chunk.size}
                    nativeBlocks.clear();nativeSamples=0
                    nativeJobs.incrementAndGet()
                    streamingWorker.execute{
                        try{
                            if(nativeFailed.get()||generation.get()!=epoch)return@execute
                            if(begin)native.start()
                            val text=native.feed(audio)
                            if(text.any{it.isLetterOrDigit()}&&!hasDecodeLoop(text)&&generation.get()==epoch&&active.get())runOnUiThread{
                                if(current?.time==started&&active.get()&&generation.get()==epoch){
                                    partialGeneration=epoch;partial=Recognition(text,"ru")
                                }
                            }
                        }catch(e:Exception){
                            nativeFailed.set(true)
                            runOnUiThread{captureWarning="流式模型不可用，已切换滚动识别"}
                        }finally{nativeJobs.decrementAndGet()}
                    }
                }
                fun drain():Boolean {
                    var drained=false
                    while(!detector.empty()) {
                        val speech=detector.front()
                        val samples=speech.samples
                        val from=origin+speech.start.toLong()*1000L/16000L
                        val until=from+samples.size.toLong()*1000L/16000L
                        detector.pop();drained=true
                        val epoch=generation.getAndIncrement()
                        if(asrJobs.get()<16) {
                            asrJobs.incrementAndGet()
                            recognition.execute {
                                try {
                                    val result=engine.transcribe(samples,final=true,mixed=useMixed,chinese=useChinese)
                                    runOnUiThread {
                                        if(current?.time==started&&partialGeneration<=epoch)partial=null
                                        run{
                                            if(plausibleCaption(result.text,samples.size))enqueue(result.text,result.language,started,api,cloud,from,until)
                                            else {
                                                captureWarning="部分语音未能可靠识别"
                                                current?.takeIf{it.time==started}?.let{session->
                                                    val pos=session.items.size
                                                    val failed=Segment("",corrected="识别未完成",error="识别异常",language=result.language,time=until,startTime=from)
                                                    current=session.copy(items=session.items+failed);saveCurrent()
                                                    for(index in playbackOrder.mark(pos)){
                                                        val ready=current?.items?.getOrNull(index)
                                                        if(autoSpeak&&ready!=null&&ready.soundEvent.isBlank()&&!ready.photoInput&&ready.translated.isNotBlank())speak(ready.translated,ready.target)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                } catch(e:Throwable) {runOnUiThread{captureWarning="识别失败，请检查语音模型"}}
                                finally {asrJobs.decrementAndGet()}
                            }
                        } else runOnUiThread {captureWarning="识别积压，部分音频未处理";partial=null}
                    }
                    return drained
                }
                while(active.get()) {
                    val n=input.read(block,0,block.size)
                    if(n<0)error("AudioRecord $n")
                    if(n==0)continue
                    val samples=FloatArray(n){block[it]/32768f}
                    val rms=sqrt(samples.sumOf{(it*it).toDouble()}/n)
                    val meterNow=android.os.SystemClock.elapsedRealtime()
                    if(meterNow-lastMeter>=80L){lastMeter=meterNow;runOnUiThread {meterHistory=meterHistory.drop(1)+(rms*5).toFloat().coerceIn(0f,1f)}}
                    capturedSamples+=n
                    // Observe all audio, including sound rejected by the speech VAD.
                    var eventOffset=0
                    while(eventOffset<n){
                        val count=minOf(n-eventOffset,eventAudio.size-eventCount)
                        samples.copyInto(eventAudio,eventCount,eventOffset,eventOffset+count)
                        eventCount+=count;eventOffset+=count
                        if(eventCount==eventAudio.size){
                            val end=origin+(capturedSamples-n+eventOffset)*1000/16000
                            val rmsEvent=sqrt(eventAudio.sumOf{(it*it).toDouble()}/eventAudio.size)
                            if(rmsEvent>.008)submitEvent(eventAudio.copyOf(),end-2000,end)
                            eventCount=0
                        }
                    }
                    detector.acceptWaveform(samples)
                    if(drain()){
                        previewBlocks.clear();previewSamples=0;lastPreview=0;preroll.clear()
                        nativeBlocks.clear();nativeSamples=0;nativeEpoch=-1
                    }
                    if(detector.isSpeechDetected()){
                        if(previewBlocks.isEmpty()){
                            previewBlocks.addAll(preroll);previewSamples=preroll.sumOf{it.size}
                        }
                        if(previewSamples<16000*8){previewBlocks.add(samples);previewSamples+=n}
                        if(useNative&&!nativeFailed.get()){
                            val epoch=generation.get()
                            val begin=nativeEpoch!=epoch
                            if(begin){nativeEpoch=epoch;nativeBlocks.addAll(preroll);nativeSamples+=preroll.sumOf{it.size}}
                            nativeBlocks.add(samples);nativeSamples+=n
                            if(begin||nativeSamples>=2560)submitNative(epoch,begin)
                        }
                        if((!useNative||nativeFailed.get())&&previewSamples>=25600 && previewSamples-lastPreview>=24000 && asrJobs.compareAndSet(0,1)){
                            val snapshot=FloatArray(previewSamples);var pos=0
                            for(chunk in previewBlocks){chunk.copyInto(snapshot,pos);pos+=chunk.size}
                            val epoch=generation.get();lastPreview=previewSamples
                            recognition.execute{
                                try{
                                    val result=engine.transcribe(snapshot,chinese=useChinese)
                                    if(result.text.isNotBlank()&&active.get()&&generation.get()==epoch)runOnUiThread{
                                        if(current?.time==started&&active.get()&&generation.get()==epoch){
                                            if(partialGeneration!=epoch)stabilizer.reset()
                                            partialGeneration=epoch
                                            partial=stabilizer.offer(result,snapshot.size)
                                        }
                                    }
                                }catch(_:Throwable){}finally{asrJobs.decrementAndGet()}
                            }
                        }
                    }else if(previewBlocks.isEmpty()){
                        preroll.addLast(samples);while(preroll.size>12)preroll.removeFirst()
                    }
                }
                detector.flush()
                drain()
            } catch(e:Exception){error=e.message?: "录音失败"}
            finally {
                runCatching{mic?.stop()};mic?.release();vad?.release();active.set(false)
                if(native!=null)streamingWorker.execute{native.close()}
                val err=error
                runOnUiThread {recording=false;finishing=true;partial=null;captureStatus=err?:"正在完成识别…"}
                recognition.execute {runOnUiThread {
                    finalizer={finishSession(started,api,cloud,err)}
                    finishWhenReady()
                }}
            }
        }.start()
    }
    private fun pauseCapture(){
        if(recording&&!finishing&&active.get()){
            pauseRequested=true
            stopCapture()
        }
    }
    private fun endConversation(){
        if(recording&&!finishing){pauseRequested=false;stopCapture();return}
        if(finishing||pending!=0)return
        val id=pausedSession?:quickOnlySession?:return
        pausedSession=null;quickOnlySession=null;pauseRequested=false
        finishSession(id,api,cloud,null)
    }
    private fun stopCapture() {
        if(active.getAndSet(false)){
            captureAccumulated+=(android.os.SystemClock.elapsedRealtime()-captureStarted).coerceAtLeast(0L)
            finishing=true;captureStatus=if(pauseRequested)"正在暂停…" else "正在结束…"
        }
    }
    private fun appendSoundEvent(id:Long,label:String,from:Long,until:Long){
        val session=current?.takeIf{it.time==id}?:return
        val pos=session.items.size
        val target=soundEventTarget(session.items,from)
        val event=Segment(soundEventText(label),translated=localizedSoundEvent(label,target),language="",target=target,time=until,startTime=from,soundEvent=label)
        current=session.copy(items=session.items+event);saveCurrent()
        for(index in playbackOrder.mark(pos)){
            val ready=current?.items?.getOrNull(index)
            if(autoSpeak&&ready!=null&&ready.soundEvent.isBlank()&&!ready.photoInput&&ready.translated.isNotBlank())speak(ready.translated,ready.target)
        }
    }
    private fun enqueue(raw:String,language:String,id:Long,config:ApiConfig,online:Boolean,from:Long,until:Long,typedInput:Boolean=false) {
        val s=current?.takeIf{it.time==id}?:return
        val pos=s.items.size
        val lang=language.ifBlank{engine.detectText(raw)}
        val target=conversationTarget(lang,raw,nativeLanguage,partnerLanguage)
        val base=Segment(raw,language=lang,target=target,time=until,startTime=from,typedInput=typedInput)
        current=s.copy(items=s.items+base,summary="")
        saveCurrent();pending++
        val localGlossary=terms
        val local=localTranslation.submit<String?>{
            val translated=runCatching{engine.offline(raw,lang,target,glossary=localGlossary)}.getOrNull()?.takeIf{validCloudTranslation(raw,it)}
            if(!translated.isNullOrBlank())runOnUiThread{
                val existing=current?.takeIf{it.time==id}?.items?.getOrNull(pos)
                if(existing!=null&&existing.translated.isBlank()&&existing.error.isBlank())
                    updateSegment(id,pos,base.copy(translated=translated,error=if(online&&config.key.isNotBlank())"本地初译" else ""))
            }
            translated
        }
        (if(lang=="ru"||lang.contains("ru+"))russianNetwork else liveNetwork).execute {
            val snapshot=currentContextForWorker(id,pos)
            val analysis=if(online&&config.key.isNotBlank()&&engine.hasInternetConnection())runCatching{engine.analyze(config,raw,snapshot.first,snapshot.second,target,!typedInput,lang)} else null
            val a=analysis?.getOrNull()
            val final=if(a!=null)base.copy(corrected=raw,translated=a.translated,scene=a.scene)
            else {
                val translated=runCatching{local.get(15,java.util.concurrent.TimeUnit.SECONDS)}.getOrNull().orEmpty()
                base.copy(translated=translated,error=when{
                    translated.isBlank()&&!engine.hasInternetConnection()->"原文已保存，联网后可整理"
                    translated.isBlank()->"翻译不可用，请检查网络或离线语言包"
                    online&&config.key.isNotBlank()&&cloud->"网络翻译不可用，已使用本地译文"
                    else->""
                })
            }
            runOnUiThread {
                updateSegment(id,pos,final);mergeTerms(a?.terms.orEmpty())
                pending=(pending-1).coerceAtLeast(0)
                for(index in playbackOrder.mark(pos)){
                    val ready=current?.takeIf{it.time==id}?.items?.getOrNull(index)
                    if(autoSpeak&&ready!=null&&ready.soundEvent.isBlank()&&!ready.photoInput&&ready.translated.isNotBlank())speak(ready.translated,ready.target)
                }
                finishWhenReady()
            }
        }
    }
    private fun finishWhenReady(){
        if(pending!=0)return
        val finish=finalizer?:return
        finalizer=null
        finish()
    }
    private fun currentContextForWorker(id:Long,pos:Int):Pair<List<Segment>,List<Term>> {
        val task=java.util.concurrent.FutureTask { (current?.takeIf{it.time==id}?.items?.take(pos)?:emptyList()) to terms }
        runOnUiThread(task)
        return task.get()
    }
    private fun updateSegment(id:Long,pos:Int,segment:Segment) {
        val s=current?.takeIf{it.time==id}?:return
        if(pos !in s.items.indices||!canReplaceRevision(s.items[pos],segment.manualRevision))return
        val list=s.items.toMutableList();list[pos]=segment;current=s.copy(items=list);saveCurrent()
    }
    private fun saveCurrent(){current?.takeIf{it.items.isNotEmpty()}?.let{persist(it)}}
    private fun persist(s:Session) {
        sessions=(sessions.filterNot{it.time==s.time}+s).sortedByDescending{it.time}
        archive.saveSessions(sessions)
    }
    private fun finishSession(id:Long,config:ApiConfig,online:Boolean,err:String?) {
        val paused=pauseRequested&&err==null
        pauseRequested=false
        finishing=false;recording=false;captureStatus=err ?: if(paused)"已暂停" else "会话已结束"
        CaptureService.stopRequested=null; stopService(android.content.Intent(this,CaptureService::class.java))
        val s=current?.takeIf{it.time==id}?:return
        saveCurrent()
        val pairChange=queuedPairChange;queuedPairChange=null
        if(paused){
            pausedSession=id;quickOnlySession=id
            if(pairChange!=null&&canChangePair())applyPair(pairChange.native,pairChange.partner)
            return
        }
        pausedSession=null;quickOnlySession=null
        if(needsSessionSummary(s)&&online&&config.key.isNotBlank()&&engine.hasInternetConnection()&&!(photoDialog&&photoSessionId==id)) summarize(s,config)
    }
    private fun summarize(s:Session,config:ApiConfig=api) {
        if(summaryBusy!=null||photoBusy&&s.items.any{it.photoInput&&it.error=="正在识别…"})return
        if(current?.time==s.time&&(recording||finishing||pending>0||pausedSession!=null))return
        if(summarySpeech(s.items).isEmpty()){message="没有可供总结的文字记录";return}
        networkConnected=engine.hasInternetConnection()
        summaryAvailability(cloud,config.key.isNotBlank(),networkConnected)?.let{
            summaryErrors=summaryErrors+(s.time to it);return
        }
        summaryErrors=summaryErrors-s.time
        summaryBusy=s.time
        network.execute {
            val result=runCatching{
                val evidence=s.items.map{item->
                    if(!item.photoInput||item.visionRead||item.photoAttachment.isBlank()||!visionAvailable(config))item
                    else runCatching{
                        val file=photoAttachments.file(item.photoAttachment)?:error("Missing photo")
                        val bitmap=photoOcr.decode(android.net.Uri.fromFile(file),3000)
                        val read=try{engine.readPhoto(config,bitmap,"zh",s.items.filter{it.startTime<=item.startTime}.takeLast(8))}finally{bitmap.recycle()}
                        item.copy(visionNotes=read.notes+"\n照片读取原文："+read.source+"\n照片译文："+read.translation,visionRead=true)
                    }.getOrElse{item}
                }
                engine.summarize(config,evidence) to evidence
            }
            runOnUiThread {
                networkConnected=engine.hasInternetConnection()
                result.onSuccess{(v,evidence)->sessionFor(s.time)?.takeIf{it.items==s.items}?.let{latest->val updated=latest.copy(summary=v,items=evidence);persist(updated);if(current?.time==s.time)current=updated}}
                    .onFailure{summaryErrors=summaryErrors+(s.time to (summaryBlocker()?:"纪要生成失败，记录已保存，可重试"))}
                summaryBusy=null
            }
        }
    }
    private fun canDeleteSession(id:Long)=current?.takeIf{recording||finishing||pending>0||pausedSession!=null}?.time!=id&&summaryBusy!=id&&!(photoBusy&&sessions.firstOrNull{it.time==id}?.items?.any{it.photoInput&&it.error=="正在识别…"}==true)
    private fun deleteSession(id:Long){
        if(!canDeleteSession(id))return
        val removed=attachmentIds(sessions.filter{it.time==id})
        sessions=sessions.filterNot{it.time==id}
        archive.saveSessions(sessions)
        photoAttachments.removeUnused(removed,attachmentIds(sessions))
        if(current?.time==id)current=null
        if(quickOnlySession==id)quickOnlySession=null
        if(pausedSession==id){pausedSession=null;captureAccumulated=0L}
        summaryErrors=summaryErrors-id
        if(viewed==id)viewed=null
    }
    private var collapsedRecordDays by mutableStateOf(setOf<String>())
    @Composable private fun NotesPage(){
        val scheme=MaterialTheme.colorScheme
        var opened by remember{mutableStateOf<Long?>(null)}
        var confirming by remember{mutableStateOf<Long?>(null)}
        var search by remember{mutableStateOf("")}
        fun close(){opened=null;confirming=null}
        val approved=terms.count{it.approved}
        val waiting=terms.size-approved
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(scheme.surfaceVariant)
            .clickable{navigate("terms")}.padding(horizontal=12.dp,vertical=12.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
            TabGlyph("notes",scheme.primary,Modifier.size(25.dp))
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                Text("词库",fontSize=16.sp,lineHeight=22.sp,fontWeight=FontWeight.Medium)
                Text("$approved 个术语"+if(waiting>0)" · $waiting 个待确认" else "",fontSize=12.sp,lineHeight=17.sp,color=scheme.onSurfaceVariant)
            }
            NavGlyph("back",scheme.onSurfaceVariant,Modifier.size(17.dp).rotate(180f))
        }
        Row(Modifier.fillMaxWidth().padding(top=10.dp),verticalAlignment=Alignment.CenterVertically){
            Text("会话记录",fontSize=17.sp,lineHeight=24.sp,fontWeight=FontWeight.Medium,modifier=Modifier.weight(1f))
            Text("${sessions.size} 条",fontSize=12.sp,color=scheme.onSurfaceVariant)
        }
        if(sessions.isEmpty()){
            Box(Modifier.fillMaxWidth().padding(vertical=44.dp),contentAlignment=Alignment.Center){
                Text("暂无会话记录",fontSize=14.sp,color=scheme.onSurfaceVariant)
            }
            return
        }
        Surface(shape=RoundedCornerShape(10.dp),color=scheme.surfaceVariant){
            Row(Modifier.fillMaxWidth().heightIn(min=44.dp).padding(horizontal=12.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(9.dp)){
                Canvas(Modifier.size(16.dp)){
                    drawCircle(scheme.onSurfaceVariant,size.width*.30f,center=Offset(size.width*.40f,size.height*.40f),style=Stroke(1.6.dp.toPx()))
                    drawLine(scheme.onSurfaceVariant,Offset(size.width*.63f,size.height*.63f),Offset(size.width*.90f,size.height*.90f),1.6.dp.toPx(),StrokeCap.Round)
                }
                BasicTextField(search,{search=it;close()},singleLine=true,modifier=Modifier.weight(1f).semantics{contentDescription="搜索会话"},
                    textStyle=TextStyle(color=scheme.onSurface,fontSize=14.sp,lineHeight=20.sp),cursorBrush=SolidColor(scheme.primary),
                    decorationBox={inner->Box{if(search.isEmpty())Text("搜索会话内容",fontSize=14.sp,color=scheme.onSurfaceVariant);inner()}})
                if(search.isNotBlank())IconButton(onClick={search="";close()},modifier=Modifier.size(34.dp)){NavGlyph("close",scheme.onSurfaceVariant,Modifier.size(18.dp))}
            }
        }
        val filtered=remember(sessions,search){
            val q=search.trim()
            sessions.filter{session->q.isBlank()||session.title.contains(q,true)||session.summary.contains(q,true)||
                session.items.any{it.raw.contains(q,true)||it.corrected.contains(q,true)||it.translated.contains(q,true)}}
                .sortedByDescending{it.time}
        }
        if(filtered.isEmpty()){Text("没有匹配的会话",fontSize=14.sp,color=scheme.onSurfaceVariant,modifier=Modifier.padding(vertical=24.dp));return}
        val dateFormat=java.text.SimpleDateFormat("yyyy年 M月 d日",Locale.CHINA)
        Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(14.dp)){
            filtered.groupBy{dateFormat.format(java.util.Date(it.time))}.forEach{(day,entries)->
                val collapsed=search.isBlank()&&day in collapsedRecordDays
                val rotation by animateFloatAsState(if(collapsed)-90f else 0f,tween(160),label="date group")
                Column(Modifier.fillMaxWidth()){
                    Row(Modifier.fillMaxWidth().heightIn(min=38.dp).clickable(enabled=search.isBlank()){
                        close()
                        collapsedRecordDays=if(collapsed)collapsedRecordDays-day else collapsedRecordDays+day
                    }.semantics{contentDescription=day+if(collapsed)"，展开" else "，折叠"},
                        verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                        Text(day,fontSize=13.sp,lineHeight=19.sp,fontWeight=FontWeight.Medium,color=scheme.onSurfaceVariant)
                        Spacer(Modifier.weight(1f))
                        Text(entries.size.toString(),fontSize=12.sp,color=scheme.onSurfaceVariant)
                        NavGlyph("down",scheme.onSurfaceVariant,Modifier.size(14.dp).rotate(rotation))
                    }
                    HorizontalDivider(color=scheme.outline.copy(alpha=.55f),thickness=.5.dp)
                    AnimatedVisibility(visible=!collapsed){
                        Column(Modifier.fillMaxWidth()){
                            entries.forEachIndexed{i,session->
                                key(session.time){
                                    if(i>0)HorizontalDivider(color=scheme.outline.copy(alpha=.40f),thickness=.5.dp)
                                    SwipeSessionRow(session,opened==session.time,confirming==session.time,canDeleteSession(session.time),
                                        onOpen={if(opened!=session.time){opened=session.time;confirming=null}},
                                        onClose={if(opened==session.time)close()},
                                        onTap={if(opened!=null)close() else {viewed=session.time;navigate("detail")}},
                                        onDelete={if(canDeleteSession(session.time)){
                                            if(confirming==session.time){deleteSession(session.time);close()}
                                            else {opened=session.time;confirming=session.time}
                                        }})
                                }
                            }
                        }
                    }
                }
            }
        }
    }
    @Composable private fun SwipeSessionRow(session:Session,open:Boolean,confirm:Boolean,enabled:Boolean,
        onOpen:()->Unit,onClose:()->Unit,onTap:()->Unit,onDelete:()->Unit){
        val scheme=MaterialTheme.colorScheme
        val density=LocalDensity.current
        val actionWidth=if(confirm)124.dp else 86.dp
        val widthPx=with(density){actionWidth.toPx()}
        var dragging by remember{mutableStateOf(false)}
        var dragOffset by remember{mutableFloatStateOf(0f)}
        val animated by animateFloatAsState(
            if(dragging)dragOffset else if(open&&enabled)-widthPx else 0f,
            if(dragging)snap() else tween(220),label="session reveal")
        val offset=if(dragging)dragOffset else animated
        Box(Modifier.fillMaxWidth().clip(RoundedCornerShape(0.dp))){
            Box(Modifier.matchParentSize(),contentAlignment=Alignment.CenterEnd){
                if(offset<-.5f||open){
                    Box(Modifier.width(actionWidth).fillMaxHeight().background(if(confirm)Color(0xFFB4232D) else Color(0xFFD83B42))
                        .clickable(enabled=enabled&&open,onClick=onDelete),contentAlignment=Alignment.Center){
                        Text(if(confirm)"确认删除" else "删除",color=Color.White,fontSize=14.sp,fontWeight=FontWeight.Medium)
                    }
                }
            }
            Row(Modifier.fillMaxWidth().offset{IntOffset(offset.roundToInt(),0)}.background(scheme.surface)
                .draggable(rememberDraggableState{delta->dragOffset=(dragOffset+delta).coerceIn(-widthPx,0f)},
                    orientation=Orientation.Horizontal,enabled=enabled,
                    onDragStarted={dragOffset=animated;dragging=true},
                    onDragStopped={velocity->
                        val reveal=shouldRevealDelete(dragOffset,widthPx,velocity)
                        if(reveal)onOpen() else onClose()
                        dragging=false
                    })
                .semantics{if(enabled)customActions=listOf(CustomAccessibilityAction(if(confirm)"确认删除记录" else "删除记录"){onDelete();true})}
                .clickable(onClick=onTap).padding(vertical=12.dp),verticalAlignment=Alignment.Top,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                Text(java.text.SimpleDateFormat("HH:mm",Locale.ROOT).format(java.util.Date(session.time)),fontSize=13.sp,lineHeight=21.sp,
                    color=scheme.onSurfaceVariant,modifier=Modifier.width(44.dp))
                Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(5.dp)){
                    val excerpt=remember(session){
                        val summary=replyBlocks(session.summary).firstOrNull{it.kind==ReplyBlockKind.PARAGRAPH||it.kind==ReplyBlockKind.BULLET||it.kind==ReplyBlockKind.NUMBERED}?.text.orEmpty()
                        val first=session.items.firstOrNull{it.soundEvent.isBlank()&&(it.translated.isNotBlank()||it.raw.isNotBlank())}
                        replySpans(summary.ifBlank{first?.translated?.ifBlank{first.raw}.orEmpty()}).joinToString(""){it.text}.replace(Regex("\\s+")," ").trim().ifBlank{"会话记录"}
                    }
                    Text(excerpt,fontSize=15.sp,lineHeight=22.sp,color=scheme.onSurface,fontWeight=FontWeight.Normal,maxLines=2,overflow=TextOverflow.Ellipsis)
                    Text("${session.items.size} 条记录"+when{summaryBusy==session.time->" · 整理中…";needsSessionSummary(session)->" · 待整理";session.summary.isNotBlank()->" · 有纪要";else->""},
                        fontSize=11.sp,lineHeight=16.sp,color=scheme.onSurfaceVariant,maxLines=1,overflow=TextOverflow.Ellipsis)
                }
                NavGlyph("back",scheme.onSurfaceVariant,Modifier.padding(top=3.dp).size(15.dp).rotate(180f))
            }
        }
    }
    @Composable private fun DetailPage() {
        val s=sessions.firstOrNull{it.time==viewed}
        if(s==null){Text("记录不存在");return}
        Text(java.text.SimpleDateFormat("yyyy年 M月 d日 HH:mm",Locale.CHINA).format(java.util.Date(s.time)),fontSize=17.sp,lineHeight=24.sp,fontWeight=FontWeight.Medium)
        Panel {
            Text("会话纪要",fontSize=16.sp,lineHeight=23.sp,fontWeight=FontWeight.Medium)
            if(s.summary.isBlank()){
                Text(if(summaryBusy==s.time)"正在生成纪要…" else summaryBlocker()?:"记录已保存，可进行 AI 整理",color=MaterialTheme.colorScheme.onSurfaceVariant,fontSize=14.sp)
                if(needsSessionSummary(s))Text("离线保存的会话也可在联网后生成纪要。",fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
            }
            else AssistantReplyText(s.summary,onCopy={copyText(it)})
            if(summaryBlocker()==null)summaryErrors[s.time]?.let{Text(it,fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)}
            Row(verticalAlignment=Alignment.CenterVertically){
                TextButton(onClick={summarize(s)},enabled=summaryBusy==null&&summaryBlocker()==null&&current?.takeIf{recording||finishing||pending>0||pausedSession!=null}?.time!=s.time&&summarySpeech(s.items).isNotEmpty(),shape=corner){NavGlyph("notes",LocalContentColor.current,Modifier.size(19.dp));Spacer(Modifier.width(7.dp));Text(if(summaryBusy==s.time)"整理中…" else if(s.summary.isBlank())"AI 整理" else "重新整理")}
                if(s.summary.isNotBlank())TextButton(onClick={copyText(s.summary)}){Text("复制")}
            }
        }
        Row(Modifier.fillMaxWidth().padding(top=6.dp),verticalAlignment=Alignment.CenterVertically){
            Text("原始记录",fontSize=16.sp,fontWeight=FontWeight.Medium,modifier=Modifier.weight(1f))
            Text("${s.items.size} 条",fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Column(Modifier.fillMaxWidth()){s.items.forEachIndexed{i,item->if(newGroup(s.items,i))GroupTime(item);CaptionPair(item,s.time,i)}}
        var confirm by remember{mutableStateOf(false)}
        TextButton(onClick={confirm=true},enabled=canDeleteSession(s.time),colors=ButtonDefaults.textButtonColors(contentColor=MaterialTheme.colorScheme.error)){Text("删除记录")}
        if(confirm)AlertDialog(onDismissRequest={confirm=false},title={Text("删除此会话？")},confirmButton={TextButton(onClick={deleteSession(s.time);navigate("notes")}){Text("删除")}},dismissButton={TextButton(onClick={confirm=false}){Text("取消")}})
    }
    private val defaultCategories=listOf("铁路与交通","工程与技术","计算机与电子","学术与教育","行政与手续","医疗与健康","生活与购物","其他","未分类")
    @Composable private fun TermsPage(){
        var search by remember{mutableStateOf("")}
        var tab by remember{mutableStateOf("已确认")}
        var category by remember{mutableStateOf("全部分类")}
        var language by remember{mutableStateOf("全部语言")}
        var categoryMenu by remember{mutableStateOf(false)}
        var languageMenu by remember{mutableStateOf(false)}
        var editing by remember{mutableStateOf<Term?>(null)}
        var adding by remember{mutableStateOf(false)}
        val categories=(defaultCategories+terms.map{it.category}).distinct()
        val iconColor=MaterialTheme.colorScheme.onSurfaceVariant
        val waiting=terms.count{!it.approved}
        val filtered=terms.filter{(if(tab=="待确认")!it.approved else it.approved)&&
            (category=="全部分类"||it.category==category)&&(language=="全部语言"||it.language==language)&&
            (search.isBlank()||it.ru.contains(search,true)||it.zh.contains(search,true)||it.example.contains(search,true)||it.category.contains(search,true))}
        Row(verticalAlignment=Alignment.CenterVertically){
            Surface(color=MaterialTheme.colorScheme.surfaceVariant,shape=RoundedCornerShape(12.dp),modifier=Modifier.weight(1f)){
                Row(Modifier.padding(horizontal=12.dp,vertical=11.dp),verticalAlignment=Alignment.CenterVertically){
                    Canvas(Modifier.size(17.dp)){drawCircle(iconColor,size.width*.32f,center=Offset(size.width*.42f,size.height*.42f),style=Stroke(1.7.dp.toPx()));drawLine(iconColor,Offset(size.width*.65f,size.height*.65f),Offset(size.width*.95f,size.height*.95f),1.7.dp.toPx(),StrokeCap.Round)}
                    Spacer(Modifier.width(8.dp))
                    BasicTextField(search,{search=it},singleLine=true,modifier=Modifier.weight(1f),textStyle=TextStyle(color=MaterialTheme.colorScheme.onSurface,fontSize=15.sp),cursorBrush=SolidColor(MaterialTheme.colorScheme.primary),decorationBox={inner->Box{if(search.isEmpty())Text("搜索术语",fontSize=15.sp,color=MaterialTheme.colorScheme.onSurfaceVariant);inner()}})
                }
            }
            IconButton(onClick={adding=true;editing=null}){Text("+",fontSize=24.sp,color=MaterialTheme.colorScheme.primary)}
        }
        Surface(shape=RoundedCornerShape(10.dp),color=MaterialTheme.colorScheme.surfaceVariant){
            Row(Modifier.fillMaxWidth().padding(3.dp)){
                for(t in listOf("已确认","待确认")){
                    val selected=tab==t
                    Surface(modifier=Modifier.weight(1f).height(36.dp).clickable{tab=t},shape=RoundedCornerShape(8.dp),color=if(selected)MaterialTheme.colorScheme.surface else Color.Transparent){
                        Box(contentAlignment=Alignment.Center){Text(if(t=="待确认"&&waiting>0)"待确认 ($waiting)" else t,fontSize=14.sp,fontWeight=if(selected)FontWeight.SemiBold else FontWeight.Normal)}
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Box{
                TextButton(onClick={categoryMenu=true}){Text("$category ▾")}
                DropdownMenu(expanded=categoryMenu,onDismissRequest={categoryMenu=false}){(listOf("全部分类")+categories).forEach{c->DropdownMenuItem(text={Text(c)},onClick={category=c;categoryMenu=false})}}
            }
            Box{
                TextButton(onClick={languageMenu=true}){Text((if(language=="全部语言")language else languageName(language))+" ▾")}
                DropdownMenu(expanded=languageMenu,onDismissRequest={languageMenu=false}){listOf("全部语言","ru","en").forEach{l->DropdownMenuItem(text={Text(if(l=="全部语言")l else languageName(l))},onClick={language=l;languageMenu=false})}}
            }
            Spacer(Modifier.weight(1f));Text("${filtered.size} 词",fontSize=12.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if(filtered.isEmpty()){
            Box(Modifier.fillMaxWidth().padding(vertical=32.dp),contentAlignment=Alignment.Center){Text(if(search.isNotBlank())"没有匹配的术语" else if(tab=="待确认")"没有待确认的术语" else "暂无术语",fontSize=15.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)}
        }
        filtered.groupBy{it.category}.toSortedMap().forEach{(group,entries)->
            Text(group,fontSize=13.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,modifier=Modifier.padding(start=6.dp,top=6.dp))
            Surface(shape=RoundedCornerShape(0.dp),color=MaterialTheme.colorScheme.surface){
                Column(Modifier.fillMaxWidth()){
                    entries.sortedWith(compareByDescending<Term>{it.count}.thenBy{it.ru.lowercase()}).forEachIndexed{i,t->
                        if(i>0)HorizontalDivider(color=MaterialTheme.colorScheme.outline.copy(alpha=.45f))
                        Row(Modifier.fillMaxWidth().clickable{editing=t}.padding(vertical=11.dp),verticalAlignment=Alignment.CenterVertically){
                            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                                Text(t.ru,fontSize=16.sp,lineHeight=22.sp,fontWeight=FontWeight.Medium,maxLines=2,overflow=TextOverflow.Ellipsis)
                                Text(t.zh,fontSize=13.sp,lineHeight=19.sp,color=MaterialTheme.colorScheme.onSurfaceVariant,maxLines=2,overflow=TextOverflow.Ellipsis)
                            }
                            Text(if(t.count>1)"${t.count} 次" else "",fontSize=11.sp,color=MaterialTheme.colorScheme.onSurfaceVariant)
                            if(!t.approved)TextButton(onClick={terms=terms.map{if(it==t)it.copy(approved=true)else it};archive.saveTerms(terms)}){Text("确认")}
                            else NavGlyph("back",MaterialTheme.colorScheme.onSurfaceVariant,Modifier.padding(start=8.dp).size(15.dp).rotate(180f))
                        }
                    }
                }
            }
        }
        if(adding||editing!=null){
            val old=editing
            var foreign by remember(old,adding){mutableStateOf(old?.ru.orEmpty())}
            var chinese by remember(old,adding){mutableStateOf(old?.zh.orEmpty())}
            var cat by remember(old,adding){mutableStateOf(old?.category?:"未分类")}
            var example by remember(old,adding){mutableStateOf(old?.example.orEmpty())}
            var menu by remember{mutableStateOf(false)}
            var confirmDelete by remember{mutableStateOf(false)}
            val close={adding=false;editing=null}
            AlertDialog(onDismissRequest=close,title={Text(if(adding)"添加术语" else "术语详情")},text={
                Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
                    OutlinedTextField(foreign,{foreign=it},label={Text("外语术语")},singleLine=true)
                    OutlinedTextField(chinese,{chinese=it},label={Text("中文释义")})
                    Box{
                        TextButton(onClick={menu=true}){Text("$cat ▾")}
                        DropdownMenu(expanded=menu,onDismissRequest={menu=false}){categories.forEach{c->DropdownMenuItem(text={Text(c)},onClick={cat=c;menu=false})}}
                    }
                    OutlinedTextField(example,{example=it},label={Text("原始例句")},minLines=2)
                    if(old!=null){
                        Text("出现 ${old.count} 次",fontSize=12.sp)
                        TextButton(onClick={speak(foreign,engine.detectText(foreign))}){Text("朗读")}
                        TextButton(onClick={confirmDelete=true},colors=ButtonDefaults.textButtonColors(contentColor=MaterialTheme.colorScheme.error)){Text("删除术语")}
                    }
                }
            },confirmButton={TextButton(onClick={
                val r=foreign.trim();val z=chinese.trim()
                val updated=Term(r,z,old?.count?:1,true,cat,example.trim(),if(engine.detectText(r)=="en")"en" else "ru")
                terms=terms.filterNot{it==old||it.ru.equals(r,true)&&it.zh==z}+updated
                archive.saveTerms(terms);close()
            },enabled=foreign.isNotBlank()&&chinese.isNotBlank()){Text(if(old?.approved==false)"保存并确认" else "保存")}},dismissButton={TextButton(onClick=close){Text("取消")}})
            if(confirmDelete&&old!=null)AlertDialog(onDismissRequest={confirmDelete=false},title={Text("删除此术语？")},confirmButton={TextButton(onClick={terms=terms.filterNot{it==old};archive.saveTerms(terms);close()}){Text("删除")}},dismissButton={TextButton(onClick={confirmDelete=false}){Text("取消")}})
        }
    }
    @Composable private fun SettingsSection(title:String?=null,footer:String?=null,content:@Composable ColumnScope.()->Unit){
        val scheme=MaterialTheme.colorScheme
        Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(6.dp)){
            if(title!=null)Text(title,fontSize=12.sp,lineHeight=17.sp,fontWeight=FontWeight.Medium,color=scheme.onSurfaceVariant,
                modifier=Modifier.padding(start=4.dp,end=4.dp))
            Surface(shape=RoundedCornerShape(12.dp),color=scheme.surface,modifier=Modifier.fillMaxWidth()){
                Column(content=content)
            }
            if(footer!=null)Text(footer,fontSize=12.sp,lineHeight=18.sp,color=scheme.onSurfaceVariant,
                modifier=Modifier.padding(horizontal=4.dp))
        }
    }
    @Composable private fun SettingsDivider(){
        HorizontalDivider(Modifier.padding(start=16.dp),thickness=0.5.dp,color=MaterialTheme.colorScheme.outline.copy(alpha=.55f))
    }
    @Composable private fun SettingsRow(label:String,value:String?=null,subtitle:String?=null,onClick:(()->Unit)?=null){
        val scheme=MaterialTheme.colorScheme
        val base=Modifier.fillMaxWidth().heightIn(min=46.dp)
        Row((if(onClick!=null)base.clickable(onClick=onClick) else base).padding(horizontal=16.dp,vertical=12.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
            Column(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(3.dp)){
                Text(label,fontSize=15.sp,lineHeight=21.sp)
                if(subtitle!=null)Text(subtitle,fontSize=13.sp,lineHeight=18.sp,color=scheme.onSurfaceVariant)
            }
            if(value!=null)Text(value,fontSize=13.sp,lineHeight=19.sp,color=scheme.onSurfaceVariant,maxLines=2,overflow=TextOverflow.Ellipsis)
            if(onClick!=null)NavGlyph("back",scheme.onSurfaceVariant.copy(alpha=.8f),Modifier.size(14.dp).rotate(180f))
        }
    }
    @Composable private fun SettingsField(label:String,value:String,onChange:(String)->Unit,placeholder:String="",secret:Boolean=false,
        trailing:@Composable (() -> Unit)?=null){
        val scheme=MaterialTheme.colorScheme
        Column(Modifier.fillMaxWidth().padding(horizontal=14.dp,vertical=10.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            Text(label,fontSize=12.sp,lineHeight=16.sp,color=scheme.onSurfaceVariant)
            Row(Modifier.fillMaxWidth().heightIn(min=32.dp),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(10.dp)){
                BasicTextField(value=value,onValueChange=onChange,modifier=Modifier.weight(1f).semantics{contentDescription=label},
                    singleLine=true,textStyle=TextStyle(fontSize=15.sp,lineHeight=21.sp,color=scheme.onSurface),
                    cursorBrush=SolidColor(scheme.primary),visualTransformation=if(secret)PasswordVisualTransformation() else VisualTransformation.None,
                    decorationBox={inner->Box{if(value.isEmpty())Text(placeholder,fontSize=15.sp,color=scheme.onSurfaceVariant);inner()}})
                trailing?.invoke()
            }
        }
    }
    @Composable private fun SettingsPage(){
        val scheme=MaterialTheme.colorScheme
        var edit by remember{mutableStateOf(api)}
        var show by remember{mutableStateOf(false)}
        val focus=LocalFocusManager.current
        val supported=balanceSupported
        val canQuery=canQueryBalance
        Column(Modifier.fillMaxWidth().padding(top=4.dp),verticalArrangement=Arrangement.spacedBy(18.dp)){
            SettingsSection("对话语言",footer="可直接在对话页顶部切换语言。"){
                var nativeMenu by remember{mutableStateOf(false)}
                var partnerMenu by remember{mutableStateOf(false)}
                Box{
                    SettingsRow("母语",value=languageName(nativeLanguage),onClick=if(!finishing&&!photoBusy&&(recording||pending==0)){{nativeMenu=true}}else null)
                    DropdownMenu(expanded=nativeMenu,onDismissRequest={nativeMenu=false}){
                        listOf("zh","ru","en").forEach{code->DropdownMenuItem(text={Text(languageName(code))},onClick={
                            nativeMenu=false
                            if(code==partnerLanguage)setPair(partnerLanguage,nativeLanguage)
                            else setPair(code,partnerLanguage)
                        })}
                    }
                }
                SettingsDivider()
                Box{
                    SettingsRow("对话语言",value=languageName(partnerLanguage),onClick=if(!finishing&&!photoBusy&&(recording||pending==0)){{partnerMenu=true}}else null)
                    DropdownMenu(expanded=partnerMenu,onDismissRequest={partnerMenu=false}){
                        listOf("zh","ru","en").filter{it!=nativeLanguage}.forEach{code->DropdownMenuItem(text={Text(languageName(code))},onClick={
                            partnerMenu=false;setPair(nativeLanguage,code)
                        })}
                    }
                }
            }
            SettingsSection("网络",footer="启用网络模式可使用云端翻译、会话纪要和术语提取。语音识别不受网络连接影响。"){
                Row(Modifier.fillMaxWidth().heightIn(min=52.dp).padding(horizontal=16.dp,vertical=6.dp),verticalAlignment=Alignment.CenterVertically){
                    Text("网络模式",fontSize=16.sp,modifier=Modifier.weight(1f))
                    Switch(checked=cloud,onCheckedChange={changeMode(it)})
                }
            }
            SettingsSection("API",footer="密钥将加密保存在此设备上。"){
                SettingsField("API Key",edit.key,{edit=edit.copy(key=it)},placeholder="未配置",secret=!show){
                    Text(if(show)"隐藏" else "显示",fontSize=14.sp,color=scheme.primary,
                        modifier=Modifier.clickable{show=!show}.padding(vertical=5.dp))
                }
                SettingsDivider()
                SettingsField("服务地址",edit.endpoint,{edit=edit.copy(endpoint=it)},placeholder="https://")
                SettingsDivider()
                SettingsField("模型",edit.model,{edit=edit.copy(model=it)},placeholder="模型名称")
                SettingsDivider()
                Text("保存配置",fontSize=16.sp,color=scheme.primary,
                    modifier=Modifier.fillMaxWidth().clickable{
                        val next=ApiConfig(edit.key.trim(),edit.endpoint.trim().trimEnd('/'),edit.model.trim())
                        if(!next.endpoint.startsWith("https://")||next.model.isBlank()){
                            message="请输入有效的 HTTPS 地址和模型名称。"
                        }else runCatching{settings.save(next)}.onSuccess{
                            if(api!=next){balance=null;balanceTime=null;balanceError="";balanceDialog=false}
                            api=next;edit=next;engine.resetCloud();focus.clearFocus();message="已保存。"
                        }.onFailure{message="无法保存配置，请重试。"}
                    }.padding(horizontal=16.dp,vertical=14.dp))
            }
            if(supported){
                SettingsSection("API 余额",footer=when{
                    api.key.isBlank()->"保存 API Key 后可查询账户余额。"
                    !cloud->"启用网络模式后可查询余额。"
                    !networkConnected->"联网后更新余额。"
                    balanceError.isNotBlank()->"无法更新余额，请稍后重试。"
                    lowApiBalance(balance,balanceThresholds)->"余额较低，请及时充值。"
                    balanceTime!=null->"上次更新 "+java.text.SimpleDateFormat("HH:mm",Locale.getDefault()).format(java.util.Date(balanceTime!!))
                    else->null
                }){
                    val amounts=balance?.amounts.orEmpty()
                    if(amounts.isEmpty()){
                        SettingsRow("可用余额",value=if(balanceLoading)"正在查询…" else "—")
                    }else amounts.forEachIndexed{i,item->
                        if(i>0)SettingsDivider()
                        SettingsRow("可用余额",value=displayBalance(item.currency,item.total))
                        SettingsDivider()
                        SettingsRow("充值余额",value=displayBalance(item.currency,item.toppedUp))
                    }
                    SettingsDivider()
                    SettingsRow("低余额提醒阈值",value=displayBalance("CNY",balanceThresholds.cny)+" / "+displayBalance("USD",balanceThresholds.usd),
                        onClick={balanceThresholdDialog=true})
                    SettingsDivider()
                    Row(Modifier.fillMaxWidth().heightIn(min=46.dp).clickable(enabled=canQuery&&!balanceLoading){balanceRefresh++}
                        .padding(horizontal=16.dp,vertical=12.dp),verticalAlignment=Alignment.CenterVertically){
                        Text("刷新余额",fontSize=16.sp,color=if(canQuery)scheme.primary else scheme.onSurfaceVariant,modifier=Modifier.weight(1f))
                        if(balanceLoading)CircularProgressIndicator(Modifier.size(16.dp),strokeWidth=2.dp)
                    }
                }
            }
            SettingsSection("朗读"){
                SettingsRow("俄语语音",value=if(localSpeech.available("ru"))"本地模型" else "系统引擎",onClick={openSpeechSettings()})
                SettingsDivider()
                SettingsRow("中英语音",value=if(localSpeech.available("zh"))"本地模型" else "系统引擎",onClick={openSpeechSettings()})
                SettingsDivider()
                SettingsRow("试听中文",onClick={speak("您好，欢迎使用 Interpreter。","zh")})
                SettingsDivider()
                SettingsRow("试听俄语",onClick={speak("Здравствуйте! Как ваши дела?","ru")})
            }
            SettingsSection("离线使用",footer="请提前下载语言包，以便在没有网络连接时使用翻译。"){
                SettingsRow("语音识别",value="已内置",subtitle="简体中文、英语、俄语")
                SettingsDivider()
                SettingsRow("照片文字识别",value="已内置",subtitle="简体中文、英语、俄语")
                SettingsDivider()
                Row(Modifier.fillMaxWidth().heightIn(min=48.dp).clickable(enabled=!downloading){
                    downloading=true;modelStatus="正在检查语言包…"
                    modelDownload.execute{
                        val r=runCatching{engine.prepareOffline()}
                        runOnUiThread{
                            downloading=false
                            modelStatus=if(r.isSuccess)"语言包已可离线使用。" else "无法下载语言包。请检查网络连接后重试。"
                        }
                    }
                }.padding(horizontal=16.dp,vertical=12.dp),verticalAlignment=Alignment.CenterVertically){
                    Text(if(downloading)"正在下载…" else if(modelStatus=="语言包已可离线使用。")"检查语言包" else "下载语言包",fontSize=16.sp,color=scheme.primary,modifier=Modifier.weight(1f))
                    if(downloading)CircularProgressIndicator(Modifier.size(17.dp),strokeWidth=2.dp)
                }
                if(modelStatus.isNotBlank()){
                    SettingsDivider()
                    Text(modelStatus,fontSize=13.sp,lineHeight=19.sp,color=scheme.onSurfaceVariant,modifier=Modifier.padding(horizontal=16.dp,vertical=12.dp))
                }
            }
            SettingsSection("隐私",footer="联网翻译会向您配置的服务发送文字及相关上下文。拍照翻译及生成纪要时，也可能发送相关照片。纯本地模式下，会话内容仅在此设备上处理；远程输入会在您明确推送时将译文发送到配对电脑。"){
                SettingsRow("会话记录",value="本机存储")
                SettingsDivider()
                SettingsRow("录音",value="不保存")
                SettingsDivider()
                SettingsRow("照片附件",value="本机存储")
            }
            SettingsSection("关于"){
                SettingsRow("版本",value=runCatching{val info=packageManager.getPackageInfo(packageName,0);info.versionName+" ("+ (if(android.os.Build.VERSION.SDK_INT>=28)info.longVersionCode else @Suppress("DEPRECATION") info.versionCode.toLong())+")"}.getOrDefault("—"))
                SettingsDivider()
                SettingsRow("GitHub",subtitle="EVGA2048/ATRL-Interpreter",onClick={
                    runCatching{startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,
                        android.net.Uri.parse("https://github.com/EVGA2048/ATRL-Interpreter")))}
                        .onFailure{message="无法打开此链接。"}
                })
            }
            Column(Modifier.fillMaxWidth().padding(top=2.dp,bottom=18.dp),horizontalAlignment=Alignment.CenterHorizontally,verticalArrangement=Arrangement.spacedBy(6.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Text("// ASTROLAB",fontSize=14.sp,letterSpacing=.7.sp,fontWeight=FontWeight.Medium,color=scheme.onSurface)
                    Spacer(Modifier.width(4.dp))
                    Canvas(Modifier.size(8.dp).offset(y=3.dp)){drawPath(Path().apply{moveTo(size.width,0f);lineTo(size.width,size.height);lineTo(0f,size.height);close()},cobalt)}
                    Spacer(Modifier.width(5.dp))
                    Text("Interpreter",fontSize=14.sp,fontWeight=FontWeight.Medium,color=scheme.onSurface)
                }
                Text("Developed by node0",fontSize=12.sp,color=scheme.onSurfaceVariant)
                Text("© 2026 ASTROLAB. All rights reserved.",fontSize=11.sp,color=scheme.onSurfaceVariant)
                Text("第三方组件适用各自的许可证。",fontSize=11.sp,color=scheme.onSurfaceVariant)
            }
        }
    }
    private fun openSpeechSettings(){
        runCatching{startActivity(android.content.Intent("com.android.settings.TTS_SETTINGS"))}
            .onFailure{message="请在系统设置中打开文字转语音。"}
    }
    private fun speak(text:String,language:String="") {
        if(text.isBlank())return
        val code=conversationLanguage(language,text)
        val locale=when(code){"zh"->Locale.SIMPLIFIED_CHINESE;"en"->Locale.US;"ru"->Locale("ru","RU");else->return}
        val label=languageName(code)
        if(localSpeech.available(code)){
            localSpeech.speak(text,code){runOnUiThread{autoSpeak=false;ttsNotice="本地语音合成失败，请检查语音包。"}}
            return
        }
        if(!ttsReady){ttsNotice="系统语音引擎尚不可用。请检查文字转语音设置。";autoSpeak=false;return}
        val t=tts?:return
        val localOnly=!cloud||!engine.hasInternetConnection()
        val voices=runCatching{t.voices}.getOrNull().orEmpty().filter{it.locale.language==locale.language&&(!localOnly||!it.isNetworkConnectionRequired)}
        val voice=voices.maxByOrNull{(if(it.locale==locale)100000 else 0)+it.quality}
        val supported=if(voice!=null)t.setVoice(voice)==TextToSpeech.SUCCESS else if(!localOnly){
            t.setLanguage(locale)>=TextToSpeech.LANG_AVAILABLE
        }else false
        if(!supported){
            autoSpeak=false
            ttsNotice=if(localOnly)"系统未提供可用的离线"+label+"语音。请安装对应语音包或更换语音引擎。" else "当前语音引擎不支持"+label+"。"
            android.util.Log.w("InterpreterTTS","unavailable language="+code+" local="+localOnly)
            return
        }
        val id=System.nanoTime().toString()
        val result=t.speak(text,TextToSpeech.QUEUE_ADD,null,id)
        android.util.Log.d("InterpreterTTS","speak language="+code+" result="+result)
        if(result!=TextToSpeech.SUCCESS){autoSpeak=false;ttsNotice="无法开始朗读，请检查语音引擎。"}
    }
    override fun onStart(){
        super.onStart();assistantForeground=true
    }
    override fun onStop(){
        assistantForeground=false
        cancelPrivateAssistant()
        super.onStop()
    }
    override fun onDestroy(){
        cancelPrivateAssistant();assistantPrivateWorker.shutdownNow()
        connectivityCallback?.let{cb->runCatching{connectivityManager?.unregisterNetworkCallback(cb)}}
        connectivityCallback=null;connectivityManager=null
        if(isFinishing){stopCapture();photoVisionWorker.shutdownNow()};super.onDestroy()
    }
}
