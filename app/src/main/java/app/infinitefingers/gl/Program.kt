package app.infinitefingers.gl

import android.content.res.AssetManager
import android.opengl.GLES30.*

class Program(assets: AssetManager, fragment: String, define: String? = null) {
    private val id = glCreateProgram()
    private val locations = HashMap<String, Int>()

    init {
        val shaders = listOf(GL_VERTEX_SHADER to "quad.vert", GL_FRAGMENT_SHADER to fragment).map { (type, file) ->
            val src = assets.open("shaders/$file").bufferedReader().use { it.readText() }
                .let { if (define != null && type == GL_FRAGMENT_SHADER) it.replaceFirst("\n", "\n#define $define\n") else it }
            glCreateShader(type).also { s ->
                glShaderSource(s, src); glCompileShader(s)
                val ok = IntArray(1); glGetShaderiv(s, GL_COMPILE_STATUS, ok, 0)
                check(ok[0] != 0) { "$file: ${glGetShaderInfoLog(s)}" }
                glAttachShader(id, s)
            }
        }
        glLinkProgram(id)
        val ok = IntArray(1); glGetProgramiv(id, GL_LINK_STATUS, ok, 0)
        check(ok[0] != 0) { "$fragment: ${glGetProgramInfoLog(id)}" }
        shaders.forEach { glDeleteShader(it) }
    }

    fun use() = glUseProgram(id)
    fun loc(name: String) = locations.getOrPut(name) { glGetUniformLocation(id, name) }
    fun f(name: String, v: Float) = glUniform1f(loc(name), v)
    fun f2(name: String, x: Float, y: Float) = glUniform2f(loc(name), x, y)
    fun f2(name: String, v: FloatArray) = glUniform2fv(loc(name), v.size / 2, v, 0)
    fun f4(name: String, v: FloatArray) = glUniform4fv(loc(name), 1, v, 0)
    fun i(name: String, v: Int) = glUniform1i(loc(name), v)
    fun draw() = glDrawArrays(GL_TRIANGLES, 0, 3)
}

/** Textura de cor com framebuffer próprio. */
class Target(val w: Int, val h: Int) {
    val tex = newTexture(GL_TEXTURE_2D)
    private val fbo = IntArray(1).also { glGenFramebuffers(1, it, 0) }[0]

    init {
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, w, h, 0, GL_RGBA, GL_UNSIGNED_BYTE, null)
        bind()
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, tex, 0)
    }

    fun bind() { glBindFramebuffer(GL_FRAMEBUFFER, fbo); glViewport(0, 0, w, h) }
    fun release() { glDeleteFramebuffers(1, intArrayOf(fbo), 0); glDeleteTextures(1, intArrayOf(tex), 0) }
}

fun newTexture(kind: Int): Int {
    val t = IntArray(1); glGenTextures(1, t, 0); glBindTexture(kind, t[0])
    glTexParameteri(kind, GL_TEXTURE_MIN_FILTER, GL_LINEAR); glTexParameteri(kind, GL_TEXTURE_MAG_FILTER, GL_LINEAR)
    glTexParameteri(kind, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE); glTexParameteri(kind, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE)
    return t[0]
}
