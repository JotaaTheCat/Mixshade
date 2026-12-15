package com.example.shadowlab

import android.app.*
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.graphics.SurfaceTexture
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Surface
import android.view.WindowManager
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10

class Slider(val name: String, val label: String, val min: Float, val max: Float, @Volatile var value: Float)

/** Ajustes compartidos entre la pantalla de sliders y el renderer. Los nombres coinciden con los uniforms. */
object Fx {
    val sliders = listOf(
        Slider("sInt", "Intensidad de sombras", -0.8f, 0.8f, -0.25f),
        Slider("sRange", "Rango de sombras", 0.2f, 0.8f, 0.5f),
        Slider("tintAmt", "Tinte en sombras", 0f, 1f, 0.5f),
        Slider("tintHue", "Tono del tinte", 0f, 1f, 0.58f),
        Slider("lc", "Contraste local", 0f, 2f, 0.6f),
        Slider("ao", "Oclusión ambiental falsa", 0f, 2f, 0.8f),
        Slider("aoR", "Radio de oclusión", 4f, 30f, 14f),
        Slider("bloom", "Bloom", 0f, 1f, 0.25f),
        Slider("vig", "Viñeteado", 0f, 1f, 0.35f),
        Slider("grain", "Grano", 0f, 0.15f, 0.04f),
        Slider("con", "Contraste", 0.7f, 1.5f, 1.12f),
        Slider("sat", "Saturación", 0f, 2f, 0.9f),
    )
}

class OverlayService : Service() {
    private var proj: MediaProjection? = null
    private var view: GLSurfaceView? = null

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("fx", "Overlay", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "fx")
            .setContentTitle("Filtro de sombras activo")
            .setSmallIcon(android.R.drawable.ic_menu_view).build()
        startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)

        val data = i?.getParcelableExtra("data", Intent::class.java)
        if (data == null) { stopSelf(); return START_NOT_STICKY }

        val mp = getSystemService(MediaProjectionManager::class.java)
            .getMediaProjection(i.getIntExtra("code", 0), data)
        mp.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { stopSelf() }
        }, Handler(Looper.getMainLooper()))
        proj = mp

        view = GLSurfaceView(this).apply {
            setEGLContextClientVersion(2)
            setRenderer(Renderer(mp, resources.displayMetrics.densityDpi))
            renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
        }
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply {
            // Android 12+ bloquea toques a través de overlays con opacidad > 0.8.
            alpha = 0.8f
        }
        getSystemService(WindowManager::class.java).addView(view, lp)
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        view?.let { getSystemService(WindowManager::class.java).removeView(it) }
        proj?.stop()
        super.onDestroy()
    }
}

private class Renderer(val proj: MediaProjection, val dpi: Int) : GLSurfaceView.Renderer {
    private var prog = 0
    private var tex = 0
    private lateinit var st: SurfaceTexture
    private var vd: VirtualDisplay? = null
    private val m = FloatArray(16)
    private var w = 1
    private var h = 1
    private val quad = ByteBuffer.allocateDirect(32).order(ByteOrder.nativeOrder()).asFloatBuffer()
        .put(floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)).also { it.position(0) }

    private val VS = "attribute vec2 p;varying vec2 v;uniform mat4 uST;" +
        "void main(){gl_Position=vec4(p,0.,1.);v=(uST*vec4(p*.5+.5,0.,1.)).xy;}"

    private val FS = "#extension GL_OES_EGL_image_external : require\n" +
        "precision mediump float;varying vec2 v;uniform samplerExternalOES t;uniform vec2 px;" +
        "uniform float sInt,sRange,tintAmt,tintHue,lc,ao,aoR,bloom,vig,grain,con,sat;" +
        "float L(vec3 c){return dot(c,vec3(.2126,.7152,.0722));}" +
        "vec3 B(vec2 u,float r){vec3 a=texture2D(t,u).rgb;" +
        "a+=texture2D(t,u+px*r*vec2(1.,0.)).rgb;a+=texture2D(t,u-px*r*vec2(1.,0.)).rgb;" +
        "a+=texture2D(t,u+px*r*vec2(0.,1.)).rgb;a+=texture2D(t,u-px*r*vec2(0.,1.)).rgb;" +
        "a+=texture2D(t,u+px*r*vec2(.7,.7)).rgb;a+=texture2D(t,u-px*r*vec2(.7,.7)).rgb;" +
        "a+=texture2D(t,u+px*r*vec2(.7,-.7)).rgb;a+=texture2D(t,u-px*r*vec2(.7,-.7)).rgb;return a/9.;}" +
        "void main(){vec3 c=texture2D(t,v).rgb;vec3 b1=B(v,3.),b2=B(v,aoR);float l=L(c);" +
        "c+=(c-b1)*lc;" +
        "c*=1.-clamp((L(b2)-l)*2.5,0.,1.)*ao;" +
        "float m=1.-smoothstep(0.,sRange,L(c));c*=1.+sInt*m;" +
        "vec3 tn=.5+.5*cos(6.2831*(tintHue+vec3(0.,.3333,.6667)));c=mix(c,c*tn*1.7,m*tintAmt);" +
        "c+=max(b2-.6,0.)*bloom;" +
        "c=(c-.5)*con+.5;c=mix(vec3(L(c)),c,sat);" +
        "c*=1.-vig*smoothstep(.35,.85,distance(v,vec2(.5)));" +
        "c+=(fract(sin(dot(v*1000.,vec2(12.9898,78.233)))*43758.5453)-.5)*grain;" +
        "gl_FragColor=vec4(clamp(c,0.,1.),1.);}"

    private fun sh(type: Int, src: String) = GLES20.glCreateShader(type).also {
        GLES20.glShaderSource(it, src); GLES20.glCompileShader(it)
    }

    override fun onSurfaceCreated(gl: GL10?, c: EGLConfig?) {
        prog = GLES20.glCreateProgram().also {
            GLES20.glAttachShader(it, sh(GLES20.GL_VERTEX_SHADER, VS))
            GLES20.glAttachShader(it, sh(GLES20.GL_FRAGMENT_SHADER, FS))
            GLES20.glLinkProgram(it)
        }
        val t = IntArray(1)
        GLES20.glGenTextures(1, t, 0)
        tex = t[0]
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)
        st = SurfaceTexture(tex)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        w = width; h = height
        GLES20.glViewport(0, 0, w, h)
        st.setDefaultBufferSize(w, h)
        val d = vd
        if (d == null) {
            vd = proj.createVirtualDisplay(
                "fx", w, h, dpi, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                Surface(st), null, null
            )
        } else d.resize(w, h, dpi)
    }

    override fun onDrawFrame(gl: GL10?) {
        st.updateTexImage()
        st.getTransformMatrix(m)
        GLES20.glUseProgram(prog)
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, tex)
        GLES20.glUniformMatrix4fv(GLES20.glGetUniformLocation(prog, "uST"), 1, false, m, 0)
        GLES20.glUniform2f(GLES20.glGetUniformLocation(prog, "px"), 1f / w, 1f / h)
        Fx.sliders.forEach { GLES20.glUniform1f(GLES20.glGetUniformLocation(prog, it.name), it.value) }
        val pl = GLES20.glGetAttribLocation(prog, "p")
        GLES20.glEnableVertexAttribArray(pl)
        GLES20.glVertexAttribPointer(pl, 2, GLES20.GL_FLOAT, false, 0, quad)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)
    }
}
