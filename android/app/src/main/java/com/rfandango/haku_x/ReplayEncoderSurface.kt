package com.rfandango.haku_x

import android.graphics.Bitmap
import android.opengl.EGL14
import android.opengl.EGLExt
import android.opengl.GLES20 as GL
import android.opengl.GLUtils
import android.view.Surface
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.roundToInt

/** Owns the EGL context on the replay encoder's thread. */
internal class ReplayEncoderSurface(
  private val width: Int,
  private val height: Int,
) : AutoCloseable {
  private var display = EGL14.EGL_NO_DISPLAY
  private var context = EGL14.EGL_NO_CONTEXT
  private var surface = EGL14.EGL_NO_SURFACE
  private var textureWidth = 0
  private var textureHeight = 0
  private val vertices = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
    put(floatArrayOf(-1f, -1f, 0f, 1f, 1f, -1f, 1f, 1f, -1f, 1f, 0f, 0f, 1f, 1f, 1f, 0f))
    position(0)
  }

  fun open(target: Surface) {
    display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
    check(display != EGL14.EGL_NO_DISPLAY && EGL14.eglInitialize(display, null, 0, null, 0))
    val attributes = intArrayOf(
      EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
      EGL14.EGL_RENDERABLE_TYPE, EGL14.EGL_OPENGL_ES2_BIT,
      EGL14.EGL_RED_SIZE, 8, EGL14.EGL_GREEN_SIZE, 8, EGL14.EGL_BLUE_SIZE, 8,
      0x3142, 1, EGL14.EGL_NONE, // EGL_RECORDABLE_ANDROID
    )
    val configs = arrayOfNulls<android.opengl.EGLConfig>(1)
    val count = IntArray(1)
    check(EGL14.eglChooseConfig(display, attributes, 0, configs, 0, 1, count, 0) && count[0] > 0)
    val config = checkNotNull(configs[0])
    context = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT,
      intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION, 2, EGL14.EGL_NONE), 0)
    surface = EGL14.eglCreateWindowSurface(display, config, target, intArrayOf(EGL14.EGL_NONE), 0)
    check(context != EGL14.EGL_NO_CONTEXT && surface != EGL14.EGL_NO_SURFACE &&
      EGL14.eglMakeCurrent(display, surface, surface, context))

    val vertex = compile(GL.GL_VERTEX_SHADER,
      "attribute vec2 position; attribute vec2 uv; varying vec2 coord;" +
        "void main(){ gl_Position=vec4(position,0.0,1.0); coord=uv; }")
    val fragment = compile(GL.GL_FRAGMENT_SHADER,
      "precision mediump float; uniform sampler2D image; varying vec2 coord;" +
        "void main(){ gl_FragColor=vec4(texture2D(image,coord).rgb,1.0); }")
    val program = GL.glCreateProgram()
    GL.glAttachShader(program, vertex)
    GL.glAttachShader(program, fragment)
    GL.glBindAttribLocation(program, 0, "position")
    GL.glBindAttribLocation(program, 1, "uv")
    GL.glLinkProgram(program)
    val linked = IntArray(1)
    GL.glGetProgramiv(program, GL.GL_LINK_STATUS, linked, 0)
    check(linked[0] != 0) { GL.glGetProgramInfoLog(program) }
    GL.glDeleteShader(vertex)
    GL.glDeleteShader(fragment)
    GL.glUseProgram(program)
    GL.glUniform1i(GL.glGetUniformLocation(program, "image"), 0)
    for (index in 0..1) {
      vertices.position(index * 2)
      GL.glVertexAttribPointer(index, 2, GL.GL_FLOAT, false, 16, vertices)
      GL.glEnableVertexAttribArray(index)
    }
    val textures = IntArray(1)
    GL.glGenTextures(1, textures, 0)
    GL.glBindTexture(GL.GL_TEXTURE_2D, textures[0])
    GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MIN_FILTER, GL.GL_LINEAR)
    GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_MAG_FILTER, GL.GL_LINEAR)
    GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_S, GL.GL_CLAMP_TO_EDGE)
    GL.glTexParameteri(GL.GL_TEXTURE_2D, GL.GL_TEXTURE_WRAP_T, GL.GL_CLAMP_TO_EDGE)
  }

  fun draw(bitmap: Bitmap, timeUs: Long) {
    if (textureWidth != bitmap.width || textureHeight != bitmap.height) {
      GLUtils.texImage2D(GL.GL_TEXTURE_2D, 0, bitmap, 0)
      textureWidth = bitmap.width
      textureHeight = bitmap.height
    } else {
      GLUtils.texSubImage2D(GL.GL_TEXTURE_2D, 0, 0, 0, bitmap)
    }
    drawTexture(timeUs)
  }

  fun drawTexture(timeUs: Long) {
    check(textureWidth > 0 && textureHeight > 0)
    val scale = minOf(width.toDouble() / textureWidth, height.toDouble() / textureHeight)
    val w = (textureWidth * scale).roundToInt()
    val h = (textureHeight * scale).roundToInt()
    GL.glViewport((width - w) / 2, (height - h) / 2, w, h)
    GL.glClearColor(0f, 0f, 0f, 1f)
    GL.glClear(GL.GL_COLOR_BUFFER_BIT)
    GL.glDrawArrays(GL.GL_TRIANGLE_STRIP, 0, 4)
    check(GL.glGetError() == GL.GL_NO_ERROR)
    check(EGLExt.eglPresentationTimeANDROID(display, surface, timeUs * 1_000))
    check(EGL14.eglSwapBuffers(display, surface))
  }

  private fun compile(type: Int, source: String): Int {
    val shader = GL.glCreateShader(type)
    GL.glShaderSource(shader, source)
    GL.glCompileShader(shader)
    val ok = IntArray(1)
    GL.glGetShaderiv(shader, GL.GL_COMPILE_STATUS, ok, 0)
    check(ok[0] != 0) { GL.glGetShaderInfoLog(shader) }
    return shader
  }

  override fun close() {
    if (display == EGL14.EGL_NO_DISPLAY) return
    EGL14.eglMakeCurrent(display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT)
    if (surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(display, surface)
    if (context != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(display, context)
    EGL14.eglTerminate(display)
    EGL14.eglReleaseThread()
    display = EGL14.EGL_NO_DISPLAY
  }
}
