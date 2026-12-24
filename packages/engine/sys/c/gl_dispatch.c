/* Cross-platform OpenGL 3.3/4.1/4.6 dispatch and cross-version state firewall.
 * Self-contained GL typedefs and constants avoid platform header drift. */

#if defined(__APPLE__) && !defined(_DARWIN_C_SOURCE)
#define _DARWIN_C_SOURCE
#endif
#if defined(__linux__) && !defined(_GNU_SOURCE)
#define _GNU_SOURCE
#endif
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#ifdef _WIN32
#include <windows.h>
#elif defined(__APPLE__)
#include <dlfcn.h>
#else
#include <dlfcn.h>
#endif

typedef unsigned int GLenum;
typedef unsigned char GLboolean;
typedef unsigned int GLbitfield;
typedef void GLvoid;
typedef signed char GLbyte;
typedef short GLshort;
typedef int GLint;
typedef unsigned char GLubyte;
typedef unsigned short GLushort;
typedef unsigned int GLuint;
typedef int GLsizei;
typedef float GLfloat;
typedef double GLdouble;
typedef char GLchar;
typedef intptr_t GLintptr;
typedef ptrdiff_t GLsizeiptr;
typedef int64_t GLint64;
typedef uint64_t GLuint64;
typedef struct __GLsync *GLsync;

_Static_assert(
    sizeof(GLint) == sizeof(int32_t) && sizeof(GLsizei) == sizeof(int32_t),
    "GLint and GLsizei must be 32-bit"
);
_Static_assert(
    sizeof(GLsync) == sizeof(uintptr_t) && sizeof(uintptr_t) <= sizeof(uint64_t),
    "GLsync must fit in uint64_t"
);

#ifdef _WIN32
#define MSYS_GLAPI __stdcall
#else
#define MSYS_GLAPI
#endif

#define GL_FALSE 0
#define GL_TRUE 1
#define GL_NONE 0
#define GL_NO_ERROR 0
#define GL_INVALID_OPERATION 0x0502u

#define GL_DEPTH_BUFFER_BIT 0x00000100u
#define GL_COLOR_BUFFER_BIT 0x00004000u

#define GL_TRIANGLES 0x0004u
#define GL_TRIANGLE_STRIP 0x0005u

#define GL_ZERO 0u
#define GL_ONE 1u
#define GL_LEQUAL 0x0203u
#define GL_SRC_ALPHA 0x0302u
#define GL_ONE_MINUS_SRC_ALPHA 0x0303u
#define GL_FUNC_ADD 0x8006u

#define GL_CULL_FACE 0x0B44u
#define GL_DEPTH_TEST 0x0B71u
#define GL_DEPTH_WRITEMASK 0x0B72u
#define GL_DEPTH_CLEAR_VALUE 0x0B73u
#define GL_DEPTH_FUNC 0x0B74u
#define GL_STENCIL_TEST 0x0B90u
#define GL_ALPHA_TEST 0x0BC0u
#define GL_BLEND 0x0BE2u
#define GL_VIEWPORT 0x0BA2u
#define GL_SCISSOR_BOX 0x0C10u
#define GL_SCISSOR_TEST 0x0C11u
#define GL_COLOR_CLEAR_VALUE 0x0C22u
#define GL_COLOR_WRITEMASK 0x0C23u

#define GL_UNPACK_ROW_LENGTH 0x0CF2u
#define GL_UNPACK_SKIP_ROWS 0x0CF3u
#define GL_UNPACK_SKIP_PIXELS 0x0CF4u
#define GL_UNPACK_ALIGNMENT 0x0CF5u
#define GL_UNPACK_SKIP_IMAGES 0x806Du
#define GL_UNPACK_IMAGE_HEIGHT 0x806Eu

#define GL_PACK_ROW_LENGTH 0x0D02u
#define GL_PACK_SKIP_ROWS 0x0D03u
#define GL_PACK_SKIP_PIXELS 0x0D04u
#define GL_PACK_ALIGNMENT 0x0D05u

#define GL_TEXTURE_2D 0x0DE1u
#define GL_RGBA8 0x8058u
#define GL_TEXTURE_BINDING_2D 0x8069u
#define GL_TEXTURE_2D_ARRAY 0x8C1Au
#define GL_TEXTURE_BINDING_2D_ARRAY 0x8C1Du
#define GL_TEXTURE_MAG_FILTER 0x2800u
#define GL_TEXTURE_MIN_FILTER 0x2801u
#define GL_TEXTURE_WRAP_S 0x2802u
#define GL_TEXTURE_WRAP_T 0x2803u
#define GL_TEXTURE_BASE_LEVEL 0x813Cu
#define GL_TEXTURE_MAX_LEVEL 0x813Du
#define GL_TEXTURE_RED_TYPE 0x8C10u
#define GL_TEXTURE_BORDER_COLOR 0x1004u
#define GL_TEXTURE_COMPARE_MODE 0x884Cu
#define GL_TEXTURE_COMPARE_FUNC 0x884Du
#define GL_COMPARE_REF_TO_TEXTURE 0x884Eu

#define GL_NEAREST 0x2600
#define GL_LINEAR 0x2601
#define GL_NEAREST_MIPMAP_NEAREST 0x2700
#define GL_LINEAR_MIPMAP_NEAREST 0x2701
#define GL_NEAREST_MIPMAP_LINEAR 0x2702
#define GL_LINEAR_MIPMAP_LINEAR 0x2703
#define GL_CLAMP_TO_BORDER 0x812D
#define GL_CLAMP_TO_EDGE 0x812F

#define GL_BYTE 0x1400u
#define GL_UNSIGNED_BYTE 0x1401u
#define GL_SHORT 0x1402u
#define GL_UNSIGNED_SHORT 0x1403u
#define GL_INT 0x1404u
#define GL_UNSIGNED_INT 0x1405u
#define GL_FLOAT 0x1406u
#define GL_HALF_FLOAT 0x140Bu
#define GL_DEPTH_COMPONENT 0x1902u
#define GL_RED 0x1903u
#define GL_RGB 0x1907u
#define GL_RGBA 0x1908u
#define GL_BGR 0x80E0u
#define GL_BGRA 0x80E1u
#define GL_RG 0x8227u

#define GL_VENDOR 0x1F00u
#define GL_RENDERER 0x1F01u
#define GL_VERSION 0x1F02u
#define GL_EXTENSIONS 0x1F03u

#define GL_BLEND_DST_RGB 0x80C8u
#define GL_BLEND_SRC_RGB 0x80C9u
#define GL_BLEND_DST_ALPHA 0x80CAu
#define GL_BLEND_SRC_ALPHA 0x80CBu
#define GL_BLEND_EQUATION_RGB 0x8009u
#define GL_BLEND_EQUATION_ALPHA 0x883Du

#define GL_DEPTH_STENCIL_ATTACHMENT 0x821Au
#define GL_MAJOR_VERSION 0x821Bu
#define GL_MINOR_VERSION 0x821Cu
#define GL_NUM_EXTENSIONS 0x821Du
#define GL_PROGRAM_BINARY_RETRIEVABLE_HINT 0x8257u
#define GL_PROGRAM_BINARY_LENGTH 0x8741u
#define GL_NUM_PROGRAM_BINARY_FORMATS 0x87FEu
#define GL_CONTEXT_PROFILE_MASK 0x9126u
#define GL_CONTEXT_CORE_PROFILE_BIT 0x00000001

#define GL_TEXTURE0 0x84C0u
#define GL_ACTIVE_TEXTURE 0x84E0u
#define GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS 0x8B4Du
#define GL_VERTEX_ARRAY_BINDING 0x85B5u
#define GL_SAMPLER_BINDING 0x8919u
#define GL_QUERY_RESULT 0x8866u
#define GL_QUERY_RESULT_AVAILABLE 0x8867u
#define GL_TIME_ELAPSED 0x88BFu

#define GL_ARRAY_BUFFER 0x8892u
#define GL_ELEMENT_ARRAY_BUFFER 0x8893u
#define GL_ARRAY_BUFFER_BINDING 0x8894u
#define GL_ELEMENT_ARRAY_BUFFER_BINDING 0x8895u
#define GL_STREAM_DRAW 0x88E0u
#define GL_STREAM_READ 0x88E1u
#define GL_DYNAMIC_DRAW 0x88E8u
#define GL_BUFFER_SIZE 0x8764u
#define GL_MAP_READ_BIT 0x0001u
#define GL_TEXTURE_BUFFER 0x8C2Au
#define GL_TEXTURE_BUFFER_BINDING 0x8C2Au
#define GL_TRANSFORM_FEEDBACK_BUFFER 0x8C8Eu
#define GL_TRANSFORM_FEEDBACK_BUFFER_BINDING 0x8C8Fu
#define GL_COPY_READ_BUFFER 0x8F36u
#define GL_COPY_WRITE_BUFFER 0x8F37u
#define GL_SHADER_STORAGE_BUFFER 0x90D2u
#define GL_SHADER_STORAGE_BUFFER_BINDING 0x90D3u
#define GL_PIXEL_PACK_BUFFER 0x88EBu
#define GL_PIXEL_UNPACK_BUFFER 0x88ECu
#define GL_PIXEL_PACK_BUFFER_BINDING 0x88EDu
#define GL_PIXEL_UNPACK_BUFFER_BINDING 0x88EFu
#define GL_DEPTH_COMPONENT24 0x81A6u
#define GL_DEPTH_COMPONENT32F 0x8CACu
#define GL_DEPTH_STENCIL 0x84F9u
#define GL_UNSIGNED_INT_24_8 0x84FAu
#define GL_DEPTH24_STENCIL8 0x88F0u
#define GL_UNIFORM_BUFFER 0x8A11u
#define GL_UNIFORM_BUFFER_BINDING 0x8A28u
#define GL_UNIFORM_BUFFER_START 0x8A29u
#define GL_UNIFORM_BUFFER_SIZE 0x8A2Au
#define GL_INVALID_INDEX 0xFFFFFFFFu
#define GL_DRAW_INDIRECT_BUFFER 0x8F3Fu
#define GL_DRAW_INDIRECT_BUFFER_BINDING 0x8F43u

#define GL_SYNC_GPU_COMMANDS_COMPLETE 0x9117u
#define GL_SYNC_FLUSH_COMMANDS_BIT 0x00000001u
#define GL_ALREADY_SIGNALED 0x911Au
#define GL_TIMEOUT_EXPIRED 0x911Bu
#define GL_CONDITION_SATISFIED 0x911Cu
#define GL_WAIT_FAILED 0x911Du

#define GL_FRAGMENT_SHADER 0x8B30u
#define GL_VERTEX_SHADER 0x8B31u
#define GL_GEOMETRY_SHADER 0x8DD9u
#define GL_COMPILE_STATUS 0x8B81u
#define GL_LINK_STATUS 0x8B82u
#define GL_INFO_LOG_LENGTH 0x8B84u
#define GL_CURRENT_PROGRAM 0x8B8Du

#define GL_DRAW_FRAMEBUFFER_BINDING 0x8CA6u
#define GL_RENDERBUFFER_BINDING 0x8CA7u
#define GL_READ_FRAMEBUFFER 0x8CA8u
#define GL_DRAW_FRAMEBUFFER 0x8CA9u
#define GL_READ_FRAMEBUFFER_BINDING 0x8CAAu
#define GL_FRAMEBUFFER_COMPLETE 0x8CD5u
#define GL_COLOR_ATTACHMENT0 0x8CE0u
#define GL_DEPTH_ATTACHMENT 0x8D00u
#define GL_FRAMEBUFFER 0x8D40u
#define GL_RENDERBUFFER 0x8D41u
#define GL_FRAMEBUFFER_SRGB 0x8DB9u
#define GL_RASTERIZER_DISCARD 0x8C89u

#define GL_MAX_DRAW_BUFFERS 0x8824u

#define MSYS_GL_TEX_UNITS 32
#define MSYS_GL_UBO_SLOTS 16
#define MSYS_GL_MAX_DRAW_BUFFERS 8
#define MSYS_GL_STATE_DRAW_BUFFERS 16
#define MSYS_GL_STATE_STACK 4
#define MSYS_GL_STATE_MAX_DEPTH 64
#define MSYS_GL_DEFAULT_PBO_RINGS 4u
#define MSYS_GL_POOL_PBO_RINGS 16u
#define MSYS_GL_MULTI_STACK 512u
#define MSYS_GL_MULTI_PTR_STACK 2048u
#define MSYS_GL_STREAM_BUF_CAP 128u
#define MSYS_GL_STREAM_GROW_MAX ((size_t)64u * 1024u * 1024u)
#define MSYS_GL_RESET_DRAW_BUFFERS_DEFAULT 8u
#define MSYS_GL_RESET_DRAW_BUFFERS_MAX 16u
_Static_assert(
    MSYS_GL_STATE_DRAW_BUFFERS >= (int)MSYS_GL_RESET_DRAW_BUFFERS_MAX,
    "MsysGlState indexed blend and color-mask snapshots must cover all resettable slots"
);

#define MSYS_GL_CAP_MULTI_DRAW_ELEMENTS_BASE_VERTEX (1u << 0)
#define MSYS_GL_CAP_MULTI_DRAW_ARRAYS_INDIRECT (1u << 1)
#define MSYS_GL_CAP_BUFFER_STORAGE (1u << 2)
#define MSYS_GL_CAP_SYNC_OBJECTS (1u << 3)
#define MSYS_GL_CAP_MULTI_DRAW_ARRAYS (1u << 4)
#define MSYS_GL_CAP_BASE_INSTANCE (1u << 5)
#define MSYS_GL_CAP_MAP_BUFFER_RANGE (1u << 6)
#define MSYS_GL_CAP_DRAW_ELEMENTS_INDIRECT (1u << 7)
#define MSYS_GL_CAP_MULTI_DRAW_ELEMENTS_INDIRECT (1u << 8)
#define MSYS_GL_CAP_TEXTURE_2D_ARRAY (1u << 9)
#define MSYS_GL_CAP_COPY_BUFFER_SUB_DATA (1u << 10)
#define MSYS_GL_CAP_DRAW_ELEMENTS_BASE_VERTEX (1u << 11)

typedef void *(*msys_loader_fn)(const char *name);
#ifdef _WIN32
typedef PROC (WINAPI *msys_wgl_gpa_fn)(LPCSTR);
typedef HGLRC (WINAPI *msys_wgl_cur_fn)(void);
#elif defined(__APPLE__)
typedef void *(*msys_cgl_cur_fn)(void);
#else
typedef void *(*msys_glx_gpa_fn)(const unsigned char *);
typedef void *(*msys_glx_cur_fn)(void);
typedef void *(*msys_egl_gpa_fn)(const char *);
typedef void *(*msys_egl_cur_fn)(void);

typedef struct MsysLinuxGlLoader {
    msys_glx_gpa_fn glx_gpa;
    msys_egl_gpa_fn egl_gpa;
} MsysLinuxGlLoader;

static void *msys_linux_egl_sym(const char *name, void **egl_mod_inout) {
    void *sym = dlsym(RTLD_DEFAULT, name);
    if (sym) return sym;
    if (!*egl_mod_inout) {
        *egl_mod_inout = dlopen("libEGL.so.1", RTLD_LAZY | RTLD_NOLOAD);
    }
    if (*egl_mod_inout) {
        return dlsym(*egl_mod_inout, name);
    }
    return NULL;
}
#endif

typedef struct MsysGlProcs {
    const GLubyte *(MSYS_GLAPI *GetString)(GLenum);
    const GLubyte *(MSYS_GLAPI *GetStringi)(GLenum, GLuint);
    GLenum (MSYS_GLAPI *GetError)(void);
    void (MSYS_GLAPI *GetIntegerv)(GLenum, GLint *);
    void (MSYS_GLAPI *GetBooleanv)(GLenum, GLboolean *);
    void (MSYS_GLAPI *GetFloatv)(GLenum, GLfloat *);
    void (MSYS_GLAPI *GetDoublev)(GLenum, GLdouble *);
    void (MSYS_GLAPI *GetIntegeri_v)(GLenum, GLuint, GLint *);
    void (MSYS_GLAPI *GetFloati_v)(GLenum, GLuint, GLfloat *);
    void (MSYS_GLAPI *GetInteger64i_v)(GLenum, GLuint, GLint64 *);
    void (MSYS_GLAPI *GetBooleani_v)(GLenum, GLuint, GLboolean *);
    GLboolean (MSYS_GLAPI *IsEnabled)(GLenum);
    GLboolean (MSYS_GLAPI *IsEnabledi)(GLenum, GLuint);
    void (MSYS_GLAPI *Enable)(GLenum);
    void (MSYS_GLAPI *Disable)(GLenum);
    void (MSYS_GLAPI *Enablei)(GLenum, GLuint);
    void (MSYS_GLAPI *Disablei)(GLenum, GLuint);
    void (MSYS_GLAPI *Viewport)(GLint, GLint, GLsizei, GLsizei);
    void (MSYS_GLAPI *ViewportIndexedf)(GLuint, GLfloat, GLfloat, GLfloat, GLfloat);
    void (MSYS_GLAPI *Scissor)(GLint, GLint, GLsizei, GLsizei);
    void (MSYS_GLAPI *BlendFunc)(GLenum, GLenum);
    void (MSYS_GLAPI *BlendFuncSeparate)(GLenum, GLenum, GLenum, GLenum);
    void (MSYS_GLAPI *BlendFuncSeparatei)(GLuint, GLenum, GLenum, GLenum, GLenum);
    void (MSYS_GLAPI *BlendEquation)(GLenum);
    void (MSYS_GLAPI *BlendEquationSeparate)(GLenum, GLenum);
    void (MSYS_GLAPI *BlendEquationi)(GLuint, GLenum);
    void (MSYS_GLAPI *BlendEquationSeparatei)(GLuint, GLenum, GLenum);
    void (MSYS_GLAPI *DepthMask)(GLboolean);
    void (MSYS_GLAPI *DepthFunc)(GLenum);
    void (MSYS_GLAPI *ColorMask)(GLboolean, GLboolean, GLboolean, GLboolean);
    void (MSYS_GLAPI *ColorMaski)(GLuint, GLboolean, GLboolean, GLboolean, GLboolean);
    void (MSYS_GLAPI *ClearColor)(GLfloat, GLfloat, GLfloat, GLfloat);
    void (MSYS_GLAPI *ClearDepth)(GLdouble);
    void (MSYS_GLAPI *Clear)(GLbitfield);
    void (MSYS_GLAPI *PixelStorei)(GLenum, GLint);
    void (MSYS_GLAPI *ReadBuffer)(GLenum);
    void (MSYS_GLAPI *ReadPixels)(GLint, GLint, GLsizei, GLsizei, GLenum, GLenum, void *);
    void (MSYS_GLAPI *Flush)(void);

    void (MSYS_GLAPI *ActiveTexture)(GLenum);
    void (MSYS_GLAPI *GenTextures)(GLsizei, GLuint *);
    void (MSYS_GLAPI *DeleteTextures)(GLsizei, const GLuint *);
    void (MSYS_GLAPI *BindTexture)(GLenum, GLuint);
    void (MSYS_GLAPI *TexParameteri)(GLenum, GLenum, GLint);
    void (MSYS_GLAPI *TexParameterfv)(GLenum, GLenum, const GLfloat *);
    void (MSYS_GLAPI *GetTexLevelParameteriv)(GLenum, GLint, GLenum, GLint *);
    void (MSYS_GLAPI *TexImage2D)(GLenum, GLint, GLint, GLsizei, GLsizei, GLint, GLenum, GLenum, const void *);
    void (MSYS_GLAPI *TexSubImage2D)(GLenum, GLint, GLint, GLint, GLsizei, GLsizei, GLenum, GLenum, const void *);
    void (MSYS_GLAPI *TexImage3D)(GLenum, GLint, GLint, GLsizei, GLsizei, GLsizei, GLint, GLenum, GLenum, const void *);
    void (MSYS_GLAPI *TexSubImage3D)(GLenum, GLint, GLint, GLint, GLint, GLsizei, GLsizei, GLsizei, GLenum, GLenum, const void *);
    void (MSYS_GLAPI *CopyTexSubImage3D)(GLenum, GLint, GLint, GLint, GLint, GLint, GLint, GLsizei, GLsizei);
    void (MSYS_GLAPI *GenerateMipmap)(GLenum);
    void (MSYS_GLAPI *GenerateTextureMipmap)(GLuint);
    void (MSYS_GLAPI *GenSamplers)(GLsizei, GLuint *);
    void (MSYS_GLAPI *DeleteSamplers)(GLsizei, const GLuint *);
    void (MSYS_GLAPI *SamplerParameteri)(GLuint, GLenum, GLint);
    void (MSYS_GLAPI *BindSampler)(GLuint, GLuint);

    GLuint (MSYS_GLAPI *CreateShader)(GLenum);
    void (MSYS_GLAPI *DeleteShader)(GLuint);
    void (MSYS_GLAPI *ShaderSource)(GLuint, GLsizei, const GLchar *const *, const GLint *);
    void (MSYS_GLAPI *CompileShader)(GLuint);
    void (MSYS_GLAPI *GetShaderiv)(GLuint, GLenum, GLint *);
    void (MSYS_GLAPI *GetShaderInfoLog)(GLuint, GLsizei, GLsizei *, GLchar *);
    GLuint (MSYS_GLAPI *CreateProgram)(void);
    void (MSYS_GLAPI *DeleteProgram)(GLuint);
    void (MSYS_GLAPI *AttachShader)(GLuint, GLuint);
    void (MSYS_GLAPI *DetachShader)(GLuint, GLuint);
    void (MSYS_GLAPI *LinkProgram)(GLuint);
    void (MSYS_GLAPI *UseProgram)(GLuint);
    void (MSYS_GLAPI *GetProgramiv)(GLuint, GLenum, GLint *);
    void (MSYS_GLAPI *GetProgramInfoLog)(GLuint, GLsizei, GLsizei *, GLchar *);
    void (MSYS_GLAPI *ProgramParameteri)(GLuint, GLenum, GLint);
    void (MSYS_GLAPI *GetProgramBinary)(GLuint, GLsizei, GLsizei *, GLenum *, void *);
    void (MSYS_GLAPI *ProgramBinary)(GLuint, GLenum, const void *, GLsizei);
    GLint (MSYS_GLAPI *GetUniformLocation)(GLuint, const GLchar *);
    void (MSYS_GLAPI *Uniform1i)(GLint, GLint);
    void (MSYS_GLAPI *Uniform1iv)(GLint, GLsizei, const GLint *);
    void (MSYS_GLAPI *Uniform2iv)(GLint, GLsizei, const GLint *);
    void (MSYS_GLAPI *Uniform1fv)(GLint, GLsizei, const GLfloat *);
    void (MSYS_GLAPI *Uniform2fv)(GLint, GLsizei, const GLfloat *);
    void (MSYS_GLAPI *Uniform3fv)(GLint, GLsizei, const GLfloat *);
    void (MSYS_GLAPI *Uniform4f)(GLint, GLfloat, GLfloat, GLfloat, GLfloat);
    void (MSYS_GLAPI *Uniform4fv)(GLint, GLsizei, const GLfloat *);
    void (MSYS_GLAPI *UniformMatrix4fv)(GLint, GLsizei, GLboolean, const GLfloat *);
    void (MSYS_GLAPI *ProgramUniform1i)(GLuint, GLint, GLint);
    void (MSYS_GLAPI *ProgramUniform4f)(GLuint, GLint, GLfloat, GLfloat, GLfloat, GLfloat);
    void (MSYS_GLAPI *ProgramUniformMatrix4fv)(GLuint, GLint, GLsizei, GLboolean, const GLfloat *);
    GLuint (MSYS_GLAPI *GetUniformBlockIndex)(GLuint, const GLchar *);
    void (MSYS_GLAPI *UniformBlockBinding)(GLuint, GLuint, GLuint);

    void (MSYS_GLAPI *GenBuffers)(GLsizei, GLuint *);
    void (MSYS_GLAPI *DeleteBuffers)(GLsizei, const GLuint *);
    void (MSYS_GLAPI *BindBuffer)(GLenum, GLuint);
    void (MSYS_GLAPI *BufferData)(GLenum, GLsizeiptr, const void *, GLenum);
    void (MSYS_GLAPI *BufferSubData)(GLenum, GLintptr, GLsizeiptr, const void *);
    void (MSYS_GLAPI *GetBufferParameteriv)(GLenum, GLenum, GLint *);
    void (MSYS_GLAPI *GetBufferParameteri64v)(GLenum, GLenum, GLint64 *);
    void (MSYS_GLAPI *BindBufferBase)(GLenum, GLuint, GLuint);
    void (MSYS_GLAPI *BindBufferRange)(GLenum, GLuint, GLuint, GLintptr, GLsizeiptr);
    void (MSYS_GLAPI *BufferStorage)(GLenum, GLsizeiptr, const void *, GLbitfield);
    void *(MSYS_GLAPI *MapBufferRange)(GLenum, GLintptr, GLsizeiptr, GLbitfield);
    void (MSYS_GLAPI *FlushMappedBufferRange)(GLenum, GLintptr, GLsizeiptr);
    GLboolean (MSYS_GLAPI *UnmapBuffer)(GLenum);
    void (MSYS_GLAPI *CopyBufferSubData)(GLenum, GLenum, GLintptr, GLintptr, GLsizeiptr);

    void (MSYS_GLAPI *GenFramebuffers)(GLsizei, GLuint *);
    void (MSYS_GLAPI *DeleteFramebuffers)(GLsizei, const GLuint *);
    void (MSYS_GLAPI *BindFramebuffer)(GLenum, GLuint);
    void (MSYS_GLAPI *FramebufferTexture2D)(GLenum, GLenum, GLenum, GLuint, GLint);
    void (MSYS_GLAPI *FramebufferRenderbuffer)(GLenum, GLenum, GLenum, GLuint);
    void (MSYS_GLAPI *GenRenderbuffers)(GLsizei, GLuint *);
    void (MSYS_GLAPI *DeleteRenderbuffers)(GLsizei, const GLuint *);
    void (MSYS_GLAPI *BindRenderbuffer)(GLenum, GLuint);
    void (MSYS_GLAPI *RenderbufferStorage)(GLenum, GLenum, GLsizei, GLsizei);
    GLenum (MSYS_GLAPI *CheckFramebufferStatus)(GLenum);
    void (MSYS_GLAPI *DrawBuffers)(GLsizei, const GLenum *);
    void (MSYS_GLAPI *BlitFramebuffer)(GLint, GLint, GLint, GLint, GLint, GLint, GLint, GLint, GLbitfield, GLenum);

    void (MSYS_GLAPI *GenVertexArrays)(GLsizei, GLuint *);
    void (MSYS_GLAPI *DeleteVertexArrays)(GLsizei, const GLuint *);
    void (MSYS_GLAPI *BindVertexArray)(GLuint);
    GLboolean (MSYS_GLAPI *IsVertexArray)(GLuint);
    void (MSYS_GLAPI *EnableVertexAttribArray)(GLuint);
    void (MSYS_GLAPI *DisableVertexAttribArray)(GLuint);
    void (MSYS_GLAPI *VertexAttribPointer)(GLuint, GLint, GLenum, GLboolean, GLsizei, const void *);
    void (MSYS_GLAPI *VertexAttribIPointer)(GLuint, GLint, GLenum, GLsizei, const void *);
    void (MSYS_GLAPI *VertexAttribDivisor)(GLuint, GLuint);
    void (MSYS_GLAPI *DrawArrays)(GLenum, GLint, GLsizei);
    void (MSYS_GLAPI *DrawArraysInstanced)(GLenum, GLint, GLsizei, GLsizei);
    void (MSYS_GLAPI *DrawArraysInstancedBaseInstance)(GLenum, GLint, GLsizei, GLsizei, GLuint);
    void (MSYS_GLAPI *DrawElementsInstanced)(GLenum, GLsizei, GLenum, const void *, GLsizei);
    void (MSYS_GLAPI *MultiDrawArrays)(GLenum, const GLint *, const GLsizei *, GLsizei);
    void (MSYS_GLAPI *DrawElementsBaseVertex)(GLenum, GLsizei, GLenum, const void *, GLint);
    void (MSYS_GLAPI *MultiDrawElementsBaseVertex)(GLenum, const GLsizei *, GLenum, const void *const *, GLsizei, const GLint *);
    void (MSYS_GLAPI *MultiDrawArraysIndirect)(GLenum, const void *, GLsizei, GLsizei);
    void (MSYS_GLAPI *DrawElementsIndirect)(GLenum, GLenum, const void *);
    void (MSYS_GLAPI *MultiDrawElementsIndirect)(GLenum, GLenum, const void *, GLsizei, GLsizei);

    void (MSYS_GLAPI *GenQueries)(GLsizei, GLuint *);
    void (MSYS_GLAPI *DeleteQueries)(GLsizei, const GLuint *);
    void (MSYS_GLAPI *BeginQuery)(GLenum, GLuint);
    void (MSYS_GLAPI *EndQuery)(GLenum);
    void (MSYS_GLAPI *GetQueryObjectuiv)(GLuint, GLenum, GLuint *);
    void (MSYS_GLAPI *GetQueryObjectui64v)(GLuint, GLenum, GLuint64 *);

    GLsync (MSYS_GLAPI *FenceSync)(GLenum, GLbitfield);
    GLenum (MSYS_GLAPI *ClientWaitSync)(GLsync, GLbitfield, GLuint64);
    void (MSYS_GLAPI *DeleteSync)(GLsync);

    int ready;
    int gl_major;
    int gl_minor;
    int is_core_profile;
    int is_gles;
    int alpha_test_supported;
    int indexed_blend_eq_supported;
    int indexed_blend_func_supported;
    int indexed_scissor_supported;
    int indexed_viewport_supported;
    int indexed_color_mask_supported;
    int mrt_fbo_created;
    int tex_unit_count;
    int hw_tex_unit_count;
    int draw_buffer_count;
    int hw_draw_buffer_count;
    int num_binary_formats;
    uint64_t indexed_dirty_mask;
    GLuint empty_vao;
    GLuint timer_q[2];
    int timer_ready;
    int timer_idx;
    int timer_active;
    int timer_primed;
    uint64_t timer_last_ns;
} MsysGlProcs;

#define MSYS_GLS_PROGRAM (1ull << 0)
#define MSYS_GLS_VAO (1ull << 1)
#define MSYS_GLS_ARRAY_BUF (1ull << 2)
#define MSYS_GLS_ELEMENT_BUF (1ull << 3)
#define MSYS_GLS_UBO_GENERIC (1ull << 4)
#define MSYS_GLS_UNPACK_BUF (1ull << 5)
#define MSYS_GLS_ACTIVE_UNIT (1ull << 6)
#define MSYS_GLS_DRAW_FBO (1ull << 7)
#define MSYS_GLS_READ_FBO (1ull << 8)
#define MSYS_GLS_VIEWPORT (1ull << 9)
#define MSYS_GLS_SCISSOR_TEST (1ull << 10)
#define MSYS_GLS_BLEND (1ull << 11)
#define MSYS_GLS_BLEND_FUNC (1ull << 12)
#define MSYS_GLS_BLEND_EQ (1ull << 13)
#define MSYS_GLS_DEPTH_TEST (1ull << 14)
#define MSYS_GLS_DEPTH_MASK (1ull << 15)
#define MSYS_GLS_DEPTH_FUNC (1ull << 16)
#define MSYS_GLS_CULL_FACE (1ull << 17)
#define MSYS_GLS_COLOR_MASK (1ull << 18)
#define MSYS_GLS_SRGB (1ull << 19)
#define MSYS_GLS_ALPHA_TEST (1ull << 20)
#define MSYS_GLS_DRAW_INDIRECT_BUF (1ull << 21)
#define MSYS_GLS_COPY_READ_BUF (1ull << 22)
#define MSYS_GLS_COPY_WRITE_BUF (1ull << 23)
#define MSYS_GLS_RASTERIZER_DISCARD (1ull << 24)
#define MSYS_GLS_STENCIL_TEST (1ull << 25)

typedef struct MsysGlState {
    uint64_t saved_mask;
    uint64_t dirty_mask;
    uint64_t prev_indexed_dirty_mask;
    uint32_t tex2d_saved_mask;
    uint32_t tex2d_dirty_mask;
    uint32_t tex2d_array_saved_mask;
    uint32_t tex2d_array_dirty_mask;
    uint32_t sampler_saved_mask;
    uint32_t sampler_dirty_mask;
    uint16_t ubo_saved_mask;
    uint16_t ubo_dirty_mask;
    uint8_t is_minimal;
    uint8_t baseline_pending;
    GLint active_texture;
    GLint tex2d[MSYS_GL_TEX_UNITS];
    GLint tex2d_array[MSYS_GL_TEX_UNITS];
    GLint sampler[MSYS_GL_TEX_UNITS];
    GLint ubo_buf[MSYS_GL_UBO_SLOTS];
    GLint64 ubo_start[MSYS_GL_UBO_SLOTS];
    GLint64 ubo_size[MSYS_GL_UBO_SLOTS];
    GLint ubo_generic;
    GLint vao;
    GLint array_buf;
    GLint element_buf;
    GLint unpack_buf;
    GLint draw_indirect_buf;
    GLint copy_read_buf;
    GLint copy_write_buf;
    GLint program;
    GLint draw_fbo;
    GLint read_fbo;
    GLfloat viewport[4];
    GLboolean scissor_test;
    GLboolean blend;
    GLint blend_src_rgb;
    GLint blend_dst_rgb;
    GLint blend_src_a;
    GLint blend_dst_a;
    GLint blend_eq_rgb;
    GLint blend_eq_a;
    GLboolean depth_test;
    GLboolean stencil_test;
    GLboolean depth_mask;
    GLint depth_func;
    GLboolean cull_face;
    GLboolean color_mask[4];
    GLboolean srgb;
    GLboolean rasterizer_discard;
    GLboolean alpha_test_checked;
    GLboolean alpha_test;
    uint8_t blend_indexed;
    uint8_t blend_func_indexed;
    uint8_t blend_eq_indexed;
    uint8_t color_mask_indexed;
    int draw_buffer_count;
    int blend_buffer_count;
    int color_mask_buffer_count;
    GLboolean blend_i[MSYS_GL_STATE_DRAW_BUFFERS];
    GLint blend_src_rgb_i[MSYS_GL_MAX_DRAW_BUFFERS];
    GLint blend_dst_rgb_i[MSYS_GL_MAX_DRAW_BUFFERS];
    GLint blend_src_a_i[MSYS_GL_MAX_DRAW_BUFFERS];
    GLint blend_dst_a_i[MSYS_GL_MAX_DRAW_BUFFERS];
    GLint blend_eq_rgb_i[MSYS_GL_MAX_DRAW_BUFFERS];
    GLint blend_eq_a_i[MSYS_GL_MAX_DRAW_BUFFERS];
    GLboolean color_mask_i[MSYS_GL_STATE_DRAW_BUFFERS][4];
} MsysGlState;

typedef struct MsysUnpackState {
    GLint pbo;
    GLint alignment;
    GLint row_length;
    GLint skip_rows;
    GLint skip_pixels;
    GLint image_height;
    GLint skip_images;
} MsysUnpackState;

typedef struct MsysPackState {
    GLint pbo;
    GLint alignment;
    GLint row_length;
    GLint skip_rows;
    GLint skip_pixels;
} MsysPackState;

typedef struct MsysPboReadRing {
    int in_use;
    uint32_t ring_gen;
    uint32_t ctx_gen;
    uint64_t stream_gen;
    uint64_t last_used_seq;
    uint32_t key_fbo;
    int32_t key_x;
    int32_t key_y;
    int32_t last_w;
    int32_t last_h;
    GLuint pbo[2];
    uint64_t fence[2];
    uint64_t cap[2];
    uint32_t pending_fbo[2];
    int32_t pending_x[2];
    int32_t pending_y[2];
    int32_t pending_w[2];
    int32_t pending_h[2];
    uint64_t pending_bytes[2];
    uint64_t pending_gen[2];
    int in_flight[2];
    int read_idx;
    int write_idx;
} MsysPboReadRing;

_Static_assert(
    MSYS_GL_TEX_UNITS == 32,
    "MsysGlCache.tex2d_valid_mask requires 32 texture units"
);
_Static_assert(
    MSYS_GL_UBO_SLOTS == 16,
    "MsysGlState.ubo_dirty_mask requires 16 UBO slots"
);

#define MSYS_GLC_PROGRAM (1ull << 0)
#define MSYS_GLC_VAO (1ull << 1)
#define MSYS_GLC_ARRAY_BUF (1ull << 2)
#define MSYS_GLC_ELEMENT_BUF (1ull << 3)
#define MSYS_GLC_ACTIVE_UNIT (1ull << 4)
#define MSYS_GLC_DRAW_FBO (1ull << 5)
#define MSYS_GLC_VIEWPORT (1ull << 6)
#define MSYS_GLC_BLEND_ENABLED (1ull << 7)
#define MSYS_GLC_DEPTH_TEST (1ull << 8)
#define MSYS_GLC_DEPTH_MASK (1ull << 9)
#define MSYS_GLC_CULL_FACE (1ull << 10)
#define MSYS_GLC_SCISSOR_ENABLED (1ull << 11)
#define MSYS_GLC_COLOR_MASK (1ull << 12)
#define MSYS_GLC_BLEND_FUNC (1ull << 13)
#define MSYS_GLC_READ_FBO (1ull << 14)
#define MSYS_GLC_BLEND_EQ (1ull << 15)
#define MSYS_GLC_DEPTH_FUNC (1ull << 16)
#define MSYS_GLC_SRGB (1ull << 17)
#define MSYS_GLC_ALPHA_TEST (1ull << 18)
#define MSYS_GLC_UBO_GENERIC (1ull << 19)
#define MSYS_GLC_UNPACK_BUF (1ull << 20)
#define MSYS_GLC_DRAW_INDIRECT_BUF (1ull << 21)
#define MSYS_GLC_COPY_READ_BUF (1ull << 22)
#define MSYS_GLC_COPY_WRITE_BUF (1ull << 23)
#define MSYS_GLC_RASTERIZER_DISCARD (1ull << 24)
#define MSYS_GLC_STENCIL_TEST (1ull << 25)

typedef struct MsysStreamBuf {
    GLuint buf;
    GLsizeiptr size;
} MsysStreamBuf;

#define MSYS_HOST_GL_SHADOW_MAGIC 0x4D474C53u /* "MGLS" */
#define MSYS_HGL_VALID_CAPS      (1u << 0)
#define MSYS_HGL_VALID_TEX0_11   (1u << 1)
#define MSYS_HGL_VALID_FBO       (1u << 2)
#define MSYS_HGL_VALID_VIEWPORT  (1u << 3)
#define MSYS_HGL_VALID_PROGRAM   (1u << 4)
#define MSYS_HGL_VALID_VAO_BUF   (1u << 5)
#define MSYS_HGL_FAST_CLEAR      (1u << 6)
#define MSYS_HGL_UBO0_5_UNUSED     (1u << 7)
#define MSYS_HGL_VALID_ELEMENT_BUF (1u << 8)

typedef struct MsysHostGlShadow {
    uint32_t magic;
    uint32_t valid_flags;
    uint32_t program;
    uint32_t draw_fbo;
    uint32_t read_fbo;
    uint32_t vao;
    uint32_t array_buf;
    uint32_t element_buf;
    int32_t viewport[4];
    uint32_t active_unit;
    uint32_t blend_src_rgb;
    uint32_t blend_dst_rgb;
    uint32_t blend_src_a;
    uint32_t blend_dst_a;
    uint32_t blend_eq_rgb;
    uint32_t blend_eq_a;
    uint32_t depth_func;
    uint32_t tex2d[12];
    uint32_t cap_bits;
    int32_t c_active_override;
    uint32_t c_tex2d_mask;
    uint32_t c_tex2d[12];
    uint32_t _pad_192;
} MsysHostGlShadow;

_Static_assert(
    sizeof(MsysHostGlShadow) == 192u,
    "MsysHostGlShadow layout must equal 192 bytes"
);

#define MSYS_OWNED_VAO_CACHE_SLOTS 512u
#define MSYS_OWNED_VAO_MAX_BITS    4096u
#define MSYS_MIP_TEX_CACHE_SLOTS   1024u

typedef struct MsysOwnedVaoEbo {
    GLuint vao;
    GLuint ebo;
} MsysOwnedVaoEbo;

typedef struct MsysMipTexEntry {
    GLuint tex;
    uint8_t ready;
} MsysMipTexEntry;

typedef struct MsysGlCache {
    int32_t enabled;
    uint8_t host_exclusives_seeded;
    uint64_t valid_mask;
    uint64_t dirty_mask;
    uint32_t tex2d_valid_mask;
    uint32_t tex2d_dirty_mask;
    uint32_t tex2d_array_valid_mask;
    uint32_t tex2d_array_dirty_mask;
    uint32_t sampler_valid_mask;
    uint16_t ubo_valid_mask;
    GLuint ubo_buf[MSYS_GL_UBO_SLOTS];
    GLint64 ubo_start[MSYS_GL_UBO_SLOTS];
    GLint64 ubo_size[MSYS_GL_UBO_SLOTS];
    uint8_t idx_blend_valid_mask;
    uint8_t idx_blend_func_valid_mask;
    GLboolean idx_blend_enabled[MSYS_GL_MAX_DRAW_BUFFERS];
    GLenum idx_blend_src_rgb[MSYS_GL_MAX_DRAW_BUFFERS];
    GLenum idx_blend_dst_rgb[MSYS_GL_MAX_DRAW_BUFFERS];
    GLenum idx_blend_src_a[MSYS_GL_MAX_DRAW_BUFFERS];
    GLenum idx_blend_dst_a[MSYS_GL_MAX_DRAW_BUFFERS];
    GLuint program;
    GLuint vao;
    GLuint array_buf;
    GLuint element_buf;
    GLuint ubo_generic;
    GLuint unpack_buf;
    GLuint draw_indirect_buf;
    GLuint copy_read_buf;
    GLuint copy_write_buf;
    uint32_t active_unit;
    GLuint tex2d[MSYS_GL_TEX_UNITS];
    GLuint tex2d_array[MSYS_GL_TEX_UNITS];
    GLuint sampler[MSYS_GL_TEX_UNITS];
    GLuint fbo;
    GLuint read_fbo;
    GLfloat viewport[4];
    GLboolean blend_enabled;
    GLboolean depth_test;
    GLboolean stencil_test;
    GLboolean depth_mask;
    GLenum depth_func;
    GLboolean cull_face;
    GLboolean scissor_enabled;
    GLboolean srgb;
    GLboolean rasterizer_discard;
    GLboolean alpha_test;
    uint8_t color_mask;
    GLenum blend_src;
    GLenum blend_dst;
    GLenum blend_src_alpha;
    GLenum blend_dst_alpha;
    GLenum blend_eq_rgb;
    GLenum blend_eq_alpha;
    uint64_t calls_saved;
    uint64_t calls_issued;
    uint64_t invalidations;
} MsysGlCache;

static MsysGlProcs g_gl;
static MsysGlCache g_gl_cache = { .enabled = 1 };
static MsysGlState g_state_stack[MSYS_GL_STATE_STACK];
static MsysGlState *g_state_extra = NULL;
static int g_state_extra_cap = 0;
static MsysPboReadRing g_default_pbo_rings[MSYS_GL_DEFAULT_PBO_RINGS];
static MsysPboReadRing g_pool_pbo_rings[MSYS_GL_POOL_PBO_RINGS];
static uint32_t g_gl_ctx_gen = 1u;
static uint64_t g_pbo_lru_seq = 0u;
static MsysStreamBuf g_stream_bufs[MSYS_GL_STREAM_BUF_CAP];
static MsysStreamBuf *g_stream_buf_extra = NULL;
static uint32_t g_stream_buf_extra_cap = 0u;
static uint32_t g_stream_buf_count = 0u;
static int g_state_depth = 0;
static int g_state_overflow = 0;
static volatile MsysHostGlShadow *g_host_gl_shadow = NULL;
static MsysOwnedVaoEbo g_owned_vao_ebo[MSYS_OWNED_VAO_CACHE_SLOTS];
static uint32_t g_owned_vao_bits[MSYS_OWNED_VAO_MAX_BITS / 32u];
static MsysMipTexEntry g_mip_tex_cache[MSYS_MIP_TEX_CACHE_SLOTS];

static void msys_owned_vao_clear_all(void) {
    memset(g_owned_vao_ebo, 0, sizeof(g_owned_vao_ebo));
    memset(g_owned_vao_bits, 0, sizeof(g_owned_vao_bits));
    memset(g_mip_tex_cache, 0, sizeof(g_mip_tex_cache));
}

static int msys_owned_vao_is_marked(GLuint vao) {
    if (vao == 0u || vao >= MSYS_OWNED_VAO_MAX_BITS) return 0;
    return (g_owned_vao_bits[vao >> 5u] & (1u << (vao & 31u))) != 0u;
}

static void msys_owned_vao_register(GLuint vao, GLuint ebo) {
    if (vao == 0u) return;
    if (vao < MSYS_OWNED_VAO_MAX_BITS) {
        g_owned_vao_bits[vao >> 5u] |= (1u << (vao & 31u));
    }
    MsysOwnedVaoEbo *ve = &g_owned_vao_ebo[vao & (MSYS_OWNED_VAO_CACHE_SLOTS - 1u)];
    ve->vao = vao;
    ve->ebo = ebo;
}

static void msys_owned_vao_unregister(GLuint vao) {
    if (vao == 0u) return;
    if (vao < MSYS_OWNED_VAO_MAX_BITS) {
        g_owned_vao_bits[vao >> 5u] &= ~(1u << (vao & 31u));
    }
    MsysOwnedVaoEbo *ve = &g_owned_vao_ebo[vao & (MSYS_OWNED_VAO_CACHE_SLOTS - 1u)];
    if (ve->vao == vao) {
        ve->vao = 0u;
        ve->ebo = 0u;
    }
}

static void msys_owned_vao_clear_ebo(GLuint ebo) {
    if (ebo == 0u) return;
    for (uint32_t i = 0u; i < MSYS_OWNED_VAO_CACHE_SLOTS; i++) {
        if (g_owned_vao_ebo[i].ebo == ebo) {
            g_owned_vao_ebo[i].ebo = 0u;
        }
    }
}

void msys_gl_set_host_shadow_addr(uint64_t addr) {
    if (addr == 0ull || (addr & 3ull) != 0ull) {
        g_host_gl_shadow = NULL;
        return;
    }
    g_host_gl_shadow = (volatile MsysHostGlShadow *)(uintptr_t)addr;
}

static void msys_host_shadow_invalidate_bits(uint32_t clear_bits) {
    if (g_state_depth == 0 && g_host_gl_shadow != NULL &&
        g_host_gl_shadow->magic == MSYS_HOST_GL_SHADOW_MAGIC) {
        g_host_gl_shadow->valid_flags &= ~clear_bits;
    }
}

static MsysStreamBuf *msys_stream_buf_at(uint32_t idx) {
    if (idx < MSYS_GL_STREAM_BUF_CAP) return &g_stream_bufs[idx];
    return &g_stream_buf_extra[idx - MSYS_GL_STREAM_BUF_CAP];
}

static void msys_stream_buf_clear(void) {
    free(g_stream_buf_extra);
    g_stream_buf_extra = NULL;
    g_stream_buf_extra_cap = 0u;
    g_stream_buf_count = 0u;
}

static void msys_stream_buf_track(GLuint buf, GLsizeiptr size) {
    if (buf == 0u || size <= 0) return;
    for (uint32_t i = 0u; i < g_stream_buf_count; i++) {
        MsysStreamBuf *entry = msys_stream_buf_at(i);
        if (entry->buf == buf) {
            entry->size = size;
            return;
        }
    }
    if (g_stream_buf_count >= MSYS_GL_STREAM_BUF_CAP) {
        uint32_t need = g_stream_buf_count - MSYS_GL_STREAM_BUF_CAP + 1u;
        if (need > g_stream_buf_extra_cap) {
            uint32_t max_u32 = UINT32_MAX - MSYS_GL_STREAM_BUF_CAP;
            size_t max_sz = SIZE_MAX / sizeof(MsysStreamBuf);
            uint32_t max_extra = max_sz < (size_t)max_u32 ? (uint32_t)max_sz : max_u32;
            if (need > max_extra) return;
            uint32_t new_cap = g_stream_buf_extra_cap > 0u
                ? (g_stream_buf_extra_cap <= (max_extra / 2u)
                    ? g_stream_buf_extra_cap * 2u
                    : max_extra)
                : MSYS_GL_STREAM_BUF_CAP;
            if (new_cap < need) new_cap = need;
            if (new_cap > max_extra) new_cap = max_extra;
            MsysStreamBuf *grown = (MsysStreamBuf *)realloc(
                g_stream_buf_extra, (size_t)new_cap * sizeof(MsysStreamBuf)
            );
            if (!grown) return;
            g_stream_buf_extra = grown;
            g_stream_buf_extra_cap = new_cap;
        }
    }
    MsysStreamBuf *slot = msys_stream_buf_at(g_stream_buf_count);
    slot->buf = buf;
    slot->size = size;
    g_stream_buf_count++;
}

static void msys_stream_buf_untrack(GLuint buf) {
    if (buf == 0u) return;
    for (uint32_t i = 0u; i < g_stream_buf_count; i++) {
        MsysStreamBuf *entry = msys_stream_buf_at(i);
        if (entry->buf == buf) {
            g_stream_buf_count--;
            if (i < g_stream_buf_count) {
                *entry = *msys_stream_buf_at(g_stream_buf_count);
            }
            return;
        }
    }
}

static GLsizeiptr msys_stream_buf_size(GLuint buf) {
    for (uint32_t i = 0u; i < g_stream_buf_count; i++) {
        MsysStreamBuf *entry = msys_stream_buf_at(i);
        if (entry->buf == buf) {
            return entry->size;
        }
    }
    return 0;
}

static MsysGlState *msys_state_at(int idx) {
    if (idx < MSYS_GL_STATE_STACK) return &g_state_stack[idx];
    return &g_state_extra[idx - MSYS_GL_STATE_STACK];
}

static void msys_state_free_extra(void) {
    free(g_state_extra);
    g_state_extra = NULL;
    g_state_extra_cap = 0;
}

static void msys_drain_errors(void);
static GLenum msys_gl_take_error(void);
static GLenum msys_buffer_binding_pname(GLenum target);
static GLuint msys_buffer_save_prev(GLenum target, GLenum pname);
static int msys_temp_bind_buf(GLenum target, GLenum pname, GLuint buf, GLuint *prev_out, int *changed_out);
uint64_t msys_gl_fence_create(void);
int32_t msys_gl_fence_wait(uint64_t fence, uint64_t timeout_ns);
void msys_gl_fence_delete(uint64_t fence);

static int msys_cache_active(void) {
    return g_gl_cache.enabled != 0 && g_state_depth > 0;
}

static void msys_cache_clear_valid(void) {
    g_gl_cache.host_exclusives_seeded = 0u;
    g_gl_cache.valid_mask = 0ull;
    g_gl_cache.tex2d_valid_mask = 0u;
    g_gl_cache.tex2d_array_valid_mask = 0u;
    g_gl_cache.sampler_valid_mask = 0u;
    g_gl_cache.ubo_valid_mask = 0u;
    g_gl_cache.idx_blend_valid_mask = 0u;
    g_gl_cache.idx_blend_func_valid_mask = 0u;
}

/* Enters g_state_depth 0 -> 1 from external Minecraft GL: preserves Marrow-exclusive
 * slots (tex2d[12..31], tex2d_array[0..31], sampler[0..31], ubo[0..15], GL_DRAW_INDIRECT_BUFFER)
 * and seeds host-shared slots directly from g_host_gl_shadow with zero glGet* calls. */
static void msys_cache_enter_from_host(void) {
    const volatile MsysHostGlShadow *hs = g_host_gl_shadow;
    if (hs == NULL || hs->magic != MSYS_HOST_GL_SHADOW_MAGIC) {
        g_gl_cache.valid_mask &= MSYS_GLC_DRAW_INDIRECT_BUF;
        g_gl_cache.tex2d_valid_mask &= 0xFFFFF000u;
        g_gl_cache.tex2d_array_valid_mask &= 0xFFFFF000u;
        g_gl_cache.sampler_valid_mask &= 0xFFFFF000u;
        g_gl_cache.ubo_valid_mask &= 0xFFC0u;
        g_gl_cache.idx_blend_valid_mask = 0u;
        g_gl_cache.idx_blend_func_valid_mask = 0u;
        return;
    }

    if (g_gl_cache.host_exclusives_seeded == 0u) {
        for (uint32_t u = 12u; u < (uint32_t)MSYS_GL_TEX_UNITS; u++) {
            g_gl_cache.tex2d[u] = 0u;
        }
        for (uint32_t u = 0u; u < (uint32_t)MSYS_GL_TEX_UNITS; u++) {
            g_gl_cache.tex2d_array[u] = 0u;
            g_gl_cache.sampler[u] = 0u;
        }
        for (uint32_t s = 0u; s < (uint32_t)MSYS_GL_UBO_SLOTS; s++) {
            g_gl_cache.ubo_buf[s] = 0u;
            g_gl_cache.ubo_start[s] = 0;
            g_gl_cache.ubo_size[s] = 0;
        }
        g_gl_cache.draw_indirect_buf = 0u;
        g_gl_cache.ubo_generic = 0u;
        g_gl_cache.tex2d_valid_mask |= 0xFFFFF000u;
        g_gl_cache.tex2d_array_valid_mask = 0xFFFFFFFFu;
        g_gl_cache.sampler_valid_mask = 0xFFFFFFFFu;
        g_gl_cache.ubo_valid_mask = 0xFFFFu;
        g_gl_cache.valid_mask |= (MSYS_GLC_DRAW_INDIRECT_BUF | MSYS_GLC_UBO_GENERIC);
        g_gl_cache.host_exclusives_seeded = 1u;
    }

    g_gl_cache.valid_mask &= (MSYS_GLC_DRAW_INDIRECT_BUF | MSYS_GLC_UBO_GENERIC);
    g_gl_cache.tex2d_valid_mask &= 0xFFFFF000u;
    g_gl_cache.idx_blend_valid_mask = 0u;
    g_gl_cache.idx_blend_func_valid_mask = 0u;
    const uint32_t vf = hs->valid_flags;
    if ((vf & MSYS_HGL_VALID_PROGRAM) != 0u) {
        g_gl_cache.program = (GLuint)hs->program;
        g_gl_cache.valid_mask |= MSYS_GLC_PROGRAM;
    }
    if ((vf & MSYS_HGL_VALID_FBO) != 0u) {
        g_gl_cache.fbo = (GLuint)hs->draw_fbo;
        g_gl_cache.read_fbo = (GLuint)hs->read_fbo;
        g_gl_cache.valid_mask |= (MSYS_GLC_DRAW_FBO | MSYS_GLC_READ_FBO);
    }
    if ((vf & MSYS_HGL_VALID_VIEWPORT) != 0u && hs->viewport[2] > 0 && hs->viewport[3] > 0) {
        g_gl_cache.viewport[0] = (GLfloat)hs->viewport[0];
        g_gl_cache.viewport[1] = (GLfloat)hs->viewport[1];
        g_gl_cache.viewport[2] = (GLfloat)hs->viewport[2];
        g_gl_cache.viewport[3] = (GLfloat)hs->viewport[3];
        g_gl_cache.valid_mask |= MSYS_GLC_VIEWPORT;
    }
    if ((vf & MSYS_HGL_VALID_VAO_BUF) != 0u) {
        g_gl_cache.vao = (GLuint)hs->vao;
        g_gl_cache.array_buf = (GLuint)hs->array_buf;
        g_gl_cache.valid_mask |= (MSYS_GLC_VAO | MSYS_GLC_ARRAY_BUF);
        if ((vf & MSYS_HGL_VALID_ELEMENT_BUF) != 0u) {
            g_gl_cache.element_buf = (GLuint)hs->element_buf;
            g_gl_cache.valid_mask |= MSYS_GLC_ELEMENT_BUF;
        }
    }
    if ((vf & MSYS_HGL_VALID_TEX0_11) != 0u) {
        int32_t ov_au = hs->c_active_override;
        uint32_t au = (ov_au >= 0 && ov_au < (int32_t)MSYS_GL_TEX_UNITS)
            ? (uint32_t)ov_au
            : hs->active_unit;
        if (au < (uint32_t)MSYS_GL_TEX_UNITS) {
            g_gl_cache.active_unit = au;
            g_gl_cache.valid_mask |= MSYS_GLC_ACTIVE_UNIT;
        }
        uint32_t cmask = hs->c_tex2d_mask;
        for (uint32_t u = 0u; u < 12u; u++) {
            g_gl_cache.tex2d[u] = ((cmask & (1u << u)) != 0u)
                ? (GLuint)hs->c_tex2d[u]
                : (GLuint)hs->tex2d[u];
        }
        g_gl_cache.tex2d_valid_mask |= 0xFFFu;
    }
    if ((vf & MSYS_HGL_VALID_CAPS) != 0u) {
        const uint32_t cb = hs->cap_bits;
        g_gl_cache.blend_enabled = (cb & (1u << 0)) ? GL_TRUE : GL_FALSE;
        g_gl_cache.depth_test = (cb & (1u << 1)) ? GL_TRUE : GL_FALSE;
        g_gl_cache.depth_mask = (cb & (1u << 2)) ? GL_TRUE : GL_FALSE;
        g_gl_cache.cull_face = (cb & (1u << 3)) ? GL_TRUE : GL_FALSE;
        g_gl_cache.scissor_enabled = (cb & (1u << 4)) ? GL_TRUE : GL_FALSE;
        g_gl_cache.color_mask = (uint8_t)((cb >> 8u) & 0x0Fu);
        g_gl_cache.srgb = GL_FALSE;
        g_gl_cache.rasterizer_discard = GL_FALSE;
        g_gl_cache.stencil_test = GL_FALSE;
        g_gl_cache.alpha_test = GL_FALSE;
        g_gl_cache.valid_mask |= (MSYS_GLC_BLEND_ENABLED | MSYS_GLC_DEPTH_TEST |
                                  MSYS_GLC_DEPTH_MASK | MSYS_GLC_CULL_FACE |
                                  MSYS_GLC_SCISSOR_ENABLED | MSYS_GLC_COLOR_MASK |
                                  MSYS_GLC_SRGB | MSYS_GLC_RASTERIZER_DISCARD |
                                  MSYS_GLC_STENCIL_TEST | MSYS_GLC_ALPHA_TEST);
        if (hs->blend_src_rgb <= 0x88FCu && hs->blend_dst_rgb <= 0x88FCu &&
            hs->blend_src_a <= 0x88FCu && hs->blend_dst_a <= 0x88FCu) {
            g_gl_cache.blend_src = (GLenum)hs->blend_src_rgb;
            g_gl_cache.blend_dst = (GLenum)hs->blend_dst_rgb;
            g_gl_cache.blend_src_alpha = (GLenum)hs->blend_src_a;
            g_gl_cache.blend_dst_alpha = (GLenum)hs->blend_dst_a;
            g_gl_cache.valid_mask |= MSYS_GLC_BLEND_FUNC;
        }
        if (hs->blend_eq_rgb > 0u && hs->blend_eq_a > 0u) {
            g_gl_cache.blend_eq_rgb = (GLenum)hs->blend_eq_rgb;
            g_gl_cache.blend_eq_alpha = (GLenum)hs->blend_eq_a;
            g_gl_cache.valid_mask |= MSYS_GLC_BLEND_EQ;
        }
        if (hs->depth_func > 0u) {
            g_gl_cache.depth_func = (GLenum)hs->depth_func;
            g_gl_cache.valid_mask |= MSYS_GLC_DEPTH_FUNC;
        }
    }
    if ((vf & MSYS_HGL_UBO0_5_UNUSED) != 0u) {
        if ((g_gl_cache.valid_mask & MSYS_GLC_UBO_GENERIC) == 0ull) {
            g_gl_cache.ubo_generic = 0u;
            g_gl_cache.valid_mask |= MSYS_GLC_UBO_GENERIC;
        }
        g_gl_cache.unpack_buf = 0u;
        g_gl_cache.copy_read_buf = 0u;
        g_gl_cache.copy_write_buf = 0u;
        g_gl_cache.valid_mask |= (MSYS_GLC_UNPACK_BUF |
                                  MSYS_GLC_COPY_READ_BUF | MSYS_GLC_COPY_WRITE_BUF);
        for (uint32_t s = 0u; s < 6u; s++) {
            uint16_t sbit = (uint16_t)(1u << s);
            if ((g_gl_cache.ubo_valid_mask & sbit) == 0u) {
                g_gl_cache.ubo_buf[s] = 0u;
                g_gl_cache.ubo_start[s] = 0;
                g_gl_cache.ubo_size[s] = 0;
                g_gl_cache.ubo_valid_mask = (uint16_t)(g_gl_cache.ubo_valid_mask | sbit);
            }
        }
    }
}

void msys_gl_cache_invalidate(void) {
    msys_cache_clear_valid();
    g_gl_cache.invalidations++;
}

uint32_t msys_gl_cache_dirty_mask(void) {
    return g_state_depth > 0 ? (uint32_t)g_gl_cache.dirty_mask : 0u;
}

uint64_t msys_gl_cache_calls_saved(void) {
    return g_gl_cache.calls_saved;
}

uint64_t msys_gl_cache_calls_issued(void) {
    return g_gl_cache.calls_issued;
}

void msys_gl_cache_reset_stats(void) {
    g_gl_cache.calls_saved = 0u;
    g_gl_cache.calls_issued = 0u;
    g_gl_cache.invalidations = 0u;
}

void msys_gl_cache_set_enabled(int32_t enabled) {
    int32_t on = enabled != 0 ? 1 : 0;
    if (g_gl_cache.enabled != on) {
        g_gl_cache.enabled = on;
        msys_cache_clear_valid();
        g_gl_cache.invalidations++;
    }
}

static GLuint msys_u32_id(GLint v) {
    return v > 0 ? (GLuint)v : 0u;
}

static uint8_t msys_pack_color_mask(GLboolean r, GLboolean g, GLboolean b, GLboolean a) {
    return (uint8_t)((r ? 1u : 0u) | (g ? 2u : 0u) | (b ? 4u : 0u) | (a ? 8u : 0u));
}

static void msys_state_mark_dirty(uint64_t sbits) {
    if (g_state_depth <= 0 || g_state_overflow > 0) return;
    MsysGlState *st = msys_state_at(g_state_depth - 1);
    st->dirty_mask |= sbits;
    g_gl_cache.dirty_mask = st->dirty_mask;
}

static int msys_state_draw_buffer_count(void) {
    int cnt = g_gl.hw_draw_buffer_count;
    if (cnt <= 0) cnt = g_gl.draw_buffer_count;
    if (cnt <= 0) cnt = 1;
    if (cnt > MSYS_GL_STATE_DRAW_BUFFERS) cnt = MSYS_GL_STATE_DRAW_BUFFERS;
    return cnt;
}

static int msys_should_save_indexed(uint64_t sbit, int force_indexed) {
    if (g_gl.draw_buffer_count <= 1) return 0;
    if (force_indexed || (g_gl.indexed_dirty_mask & sbit) != 0ull) return 1;
    return 0;
}

static int msys_has_indexed_blend_func(void) {
    return g_gl.indexed_blend_func_supported != 0 &&
           g_gl.GetIntegeri_v != NULL &&
           g_gl.BlendFuncSeparatei != NULL;
}

static int msys_has_indexed_blend_eq(void) {
    return g_gl.indexed_blend_eq_supported != 0 &&
           g_gl.GetIntegeri_v != NULL &&
           (g_gl.BlendEquationSeparatei != NULL || g_gl.BlendEquationi != NULL);
}

static int msys_can_set_blend_eq_indexed_all(const GLint *rgb_i, const GLint *a_i, int cnt) {
    if (g_gl.BlendEquationSeparatei != NULL) return 1;
    if (g_gl.BlendEquationi == NULL) return 0;
    for (int bi = 0; bi < cnt; bi++) {
        if (rgb_i[bi] != a_i[bi]) return 0;
    }
    return 1;
}

static void msys_set_blend_eq_indexed(GLuint buf, GLenum rgb, GLenum alpha) {
    if (g_gl.BlendEquationSeparatei != NULL) {
        g_gl.BlendEquationSeparatei(buf, rgb, alpha);
    } else if (g_gl.BlendEquationi != NULL && rgb == alpha) {
        g_gl.BlendEquationi(buf, rgb);
    }
}

static int msys_has_indexed_scissor(void) {
    return g_gl.indexed_scissor_supported != 0 &&
           g_gl.IsEnabledi != NULL &&
           g_gl.Enablei != NULL &&
           g_gl.Disablei != NULL;
}

static GLboolean msys_scissor_is_enabled(void) {
    if (msys_has_indexed_scissor()) {
        return g_gl.IsEnabledi(GL_SCISSOR_TEST, 0u) ? GL_TRUE : GL_FALSE;
    }
    return (g_gl.IsEnabled && g_gl.IsEnabled(GL_SCISSOR_TEST)) ? GL_TRUE : GL_FALSE;
}

static int msys_scissor_set(GLboolean on) {
    if (msys_has_indexed_scissor()) {
        if (on) {
            g_gl.Enablei(GL_SCISSOR_TEST, 0u);
        } else {
            g_gl.Disablei(GL_SCISSOR_TEST, 0u);
        }
        return 1;
    }
    if (on) {
        if (!g_gl.Enable) return 0;
        g_gl.Enable(GL_SCISSOR_TEST);
    } else {
        if (!g_gl.Disable) return 0;
        g_gl.Disable(GL_SCISSOR_TEST);
    }
    return 1;
}

static int msys_has_indexed_viewport(void) {
    return g_gl.indexed_viewport_supported != 0 &&
           g_gl.GetFloati_v != NULL &&
           g_gl.ViewportIndexedf != NULL;
}

static void msys_viewport_set(GLfloat x, GLfloat y, GLfloat w, GLfloat h) {
    if (msys_has_indexed_viewport()) {
        g_gl.ViewportIndexedf(0u, x, y, w, h);
    } else {
        g_gl.Viewport((GLint)x, (GLint)y, (GLsizei)w, (GLsizei)h);
    }
}

static int msys_tex_unit_valid(uint32_t unit) {
    return g_gl.hw_tex_unit_count > 0 &&
           unit < (uint32_t)g_gl.hw_tex_unit_count &&
           unit < 1024u;
}

static int msys_has_indexed_blend(void) {
    return !g_gl.is_gles &&
           g_gl.gl_major >= 3 &&
           g_gl.IsEnabledi != NULL &&
           g_gl.Enablei != NULL &&
           g_gl.Disablei != NULL;
}

static int msys_has_indexed_color_mask(void) {
    return g_gl.indexed_color_mask_supported != 0 &&
           g_gl.GetBooleani_v != NULL &&
           g_gl.ColorMaski != NULL;
}

static void msys_state_save_slot_ex(uint64_t sbit, int force_indexed) {
    if (g_state_depth <= 0 || g_state_overflow > 0 || !g_gl.ready) return;
    MsysGlState *st = msys_state_at(g_state_depth - 1);
    if ((st->saved_mask & sbit) != 0ull) return;
    int active = msys_cache_active();
    switch (sbit) {
        case MSYS_GLS_PROGRAM: {
            if (active && (g_gl_cache.valid_mask & MSYS_GLC_PROGRAM) != 0u) {
                st->program = (GLint)g_gl_cache.program;
            } else {
                GLint v = 0;
                if (g_gl.GetIntegerv) g_gl.GetIntegerv(GL_CURRENT_PROGRAM, &v);
                st->program = v;
                if (active) {
                    g_gl_cache.program = msys_u32_id(v);
                    g_gl_cache.valid_mask |= MSYS_GLC_PROGRAM;
                }
            }
            break;
        }
        case MSYS_GLS_VAO: {
            if (active && (g_gl_cache.valid_mask & MSYS_GLC_VAO) != 0u) {
                st->vao = (GLint)g_gl_cache.vao;
            } else {
                GLint v = 0;
                if (g_gl.GetIntegerv) g_gl.GetIntegerv(GL_VERTEX_ARRAY_BINDING, &v);
                st->vao = v;
                if (active) {
                    g_gl_cache.vao = msys_u32_id(v);
                    g_gl_cache.valid_mask |= MSYS_GLC_VAO;
                }
            }
            break;
        }
        case MSYS_GLS_ARRAY_BUF: {
            if (active && (g_gl_cache.valid_mask & MSYS_GLC_ARRAY_BUF) != 0u) {
                st->array_buf = (GLint)g_gl_cache.array_buf;
            } else {
                GLint v = 0;
                if (g_gl.GetIntegerv) g_gl.GetIntegerv(GL_ARRAY_BUFFER_BINDING, &v);
                st->array_buf = v;
                if (active) {
                    g_gl_cache.array_buf = msys_u32_id(v);
                    g_gl_cache.valid_mask |= MSYS_GLC_ARRAY_BUF;
                }
            }
            break;
        }
        case MSYS_GLS_ELEMENT_BUF: {
            if (active && (g_gl_cache.valid_mask & MSYS_GLC_ELEMENT_BUF) != 0u) {
                st->element_buf = (GLint)g_gl_cache.element_buf;
            } else {
                GLint v = 0;
                if (g_gl.GetIntegerv) g_gl.GetIntegerv(GL_ELEMENT_ARRAY_BUFFER_BINDING, &v);
                st->element_buf = v;
                if (active) {
                    g_gl_cache.element_buf = msys_u32_id(v);
                    g_gl_cache.valid_mask |= MSYS_GLC_ELEMENT_BUF;
                }
            }
            break;
        }
        case MSYS_GLS_UBO_GENERIC: {
            if (active && (g_gl_cache.valid_mask & MSYS_GLC_UBO_GENERIC) != 0u) {
                st->ubo_generic = (GLint)g_gl_cache.ubo_generic;
            } else {
                GLint v = 0;
                if (g_gl.GetIntegerv) g_gl.GetIntegerv(GL_UNIFORM_BUFFER_BINDING, &v);
                st->ubo_generic = v;
                if (active) {
                    g_gl_cache.ubo_generic = msys_u32_id(v);
                    g_gl_cache.valid_mask |= MSYS_GLC_UBO_GENERIC;
                }
            }
            break;
        }
        case MSYS_GLS_UNPACK_BUF: {
            if (active && (g_gl_cache.valid_mask & MSYS_GLC_UNPACK_BUF) != 0ull) {
                st->unpack_buf = (GLint)g_gl_cache.unpack_buf;
            } else {
                GLint v = 0;
                if (g_gl.GetIntegerv) g_gl.GetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING, &v);
                st->unpack_buf = v;
                if (active) {
                    g_gl_cache.unpack_buf = msys_u32_id(v);
                    g_gl_cache.valid_mask |= MSYS_GLC_UNPACK_BUF;
                }
            }
            break;
        }
        case MSYS_GLS_DRAW_INDIRECT_BUF: {
            if (active && (g_gl_cache.valid_mask & MSYS_GLC_DRAW_INDIRECT_BUF) != 0ull) {
                st->draw_indirect_buf = (GLint)g_gl_cache.draw_indirect_buf;
            } else {
                GLint v = 0;
                if (g_gl.GetIntegerv) g_gl.GetIntegerv(GL_DRAW_INDIRECT_BUFFER_BINDING, &v);
                st->draw_indirect_buf = v;
                if (active) {
                    g_gl_cache.draw_indirect_buf = msys_u32_id(v);
                    g_gl_cache.valid_mask |= MSYS_GLC_DRAW_INDIRECT_BUF;
                }
            }
            break;
        }
        case MSYS_GLS_COPY_READ_BUF: {
            if (active && (g_gl_cache.valid_mask & MSYS_GLC_COPY_READ_BUF) != 0ull) {
                st->copy_read_buf = (GLint)g_gl_cache.copy_read_buf;
            } else {
                GLint v = 0;
                if (g_gl.GetIntegerv) g_gl.GetIntegerv(GL_COPY_READ_BUFFER, &v);
                st->copy_read_buf = v;
                if (active) {
                    g_gl_cache.copy_read_buf = msys_u32_id(v);
                    g_gl_cache.valid_mask |= MSYS_GLC_COPY_READ_BUF;
                }
            }
            break;
        }
        case MSYS_GLS_COPY_WRITE_BUF: {
            if (active && (g_gl_cache.valid_mask & MSYS_GLC_COPY_WRITE_BUF) != 0ull) {
                st->copy_write_buf = (GLint)g_gl_cache.copy_write_buf;
            } else {
                GLint v = 0;
                if (g_gl.GetIntegerv) g_gl.GetIntegerv(GL_COPY_WRITE_BUFFER, &v);
                st->copy_write_buf = v;
                if (active) {
                    g_gl_cache.copy_write_buf = msys_u32_id(v);
                    g_gl_cache.valid_mask |= MSYS_GLC_COPY_WRITE_BUF;
                }
            }
            break;
        }
        case MSYS_GLS_ACTIVE_UNIT: {
            if (active && (g_gl_cache.valid_mask & MSYS_GLC_ACTIVE_UNIT) != 0u) {
                st->active_texture = (GLint)(GL_TEXTURE0 + (GLenum)g_gl_cache.active_unit);
            } else {
                GLint v = (GLint)GL_TEXTURE0;
                if (g_gl.GetIntegerv) g_gl.GetIntegerv(GL_ACTIVE_TEXTURE, &v);
                if (v < (GLint)GL_TEXTURE0) v = (GLint)GL_TEXTURE0;
                st->active_texture = v;
                if (active) {
                    g_gl_cache.active_unit = (uint32_t)(v - (GLint)GL_TEXTURE0);
                    g_gl_cache.valid_mask |= MSYS_GLC_ACTIVE_UNIT;
                }
            }
            break;
        }
        case MSYS_GLS_DRAW_FBO: {
            if (active && (g_gl_cache.valid_mask & MSYS_GLC_DRAW_FBO) != 0u) {
                st->draw_fbo = (GLint)g_gl_cache.fbo;
            } else {
                GLint v = 0;
                if (g_gl.GetIntegerv) g_gl.GetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &v);
                st->draw_fbo = v;
                if (active) {
                    g_gl_cache.fbo = msys_u32_id(v);
                    g_gl_cache.valid_mask |= MSYS_GLC_DRAW_FBO;
                }
            }
            break;
        }
        case MSYS_GLS_READ_FBO: {
            if (active && (g_gl_cache.valid_mask & MSYS_GLC_READ_FBO) != 0u) {
                st->read_fbo = (GLint)g_gl_cache.read_fbo;
            } else {
                GLint v = 0;
                if (g_gl.GetIntegerv) g_gl.GetIntegerv(GL_READ_FRAMEBUFFER_BINDING, &v);
                st->read_fbo = v;
                if (active) {
                    g_gl_cache.read_fbo = msys_u32_id(v);
                    g_gl_cache.valid_mask |= MSYS_GLC_READ_FBO;
                }
            }
            break;
        }
        case MSYS_GLS_VIEWPORT: {
            if (active && (g_gl_cache.valid_mask & MSYS_GLC_VIEWPORT) != 0ull) {
                memcpy(st->viewport, g_gl_cache.viewport, sizeof(st->viewport));
            } else {
                GLfloat vp[4] = { 0.0f, 0.0f, 0.0f, 0.0f };
                if (msys_has_indexed_viewport()) {
                    g_gl.GetFloati_v(GL_VIEWPORT, 0u, vp);
                } else if (g_gl.GetIntegerv) {
                    GLint vpi[4] = { 0, 0, 0, 0 };
                    g_gl.GetIntegerv(GL_VIEWPORT, vpi);
                    for (int i = 0; i < 4; i++) vp[i] = (GLfloat)vpi[i];
                }
                memcpy(st->viewport, vp, sizeof(st->viewport));
                if (active) {
                    memcpy(g_gl_cache.viewport, vp, sizeof(g_gl_cache.viewport));
                    g_gl_cache.valid_mask |= MSYS_GLC_VIEWPORT;
                }
            }
            break;
        }
        case MSYS_GLS_SCISSOR_TEST:
        case MSYS_GLS_BLEND:
        case MSYS_GLS_DEPTH_TEST:
        case MSYS_GLS_STENCIL_TEST:
        case MSYS_GLS_CULL_FACE:
        case MSYS_GLS_SRGB:
        case MSYS_GLS_RASTERIZER_DISCARD: {
            GLenum cap = GL_BLEND;
            uint64_t cbit = MSYS_GLC_BLEND_ENABLED;
            GLboolean *cslot = &g_gl_cache.blend_enabled;
            GLboolean *sslot = &st->blend;
            if (sbit == MSYS_GLS_SCISSOR_TEST) {
                cap = GL_SCISSOR_TEST;
                cbit = MSYS_GLC_SCISSOR_ENABLED;
                cslot = &g_gl_cache.scissor_enabled;
                sslot = &st->scissor_test;
            } else if (sbit == MSYS_GLS_DEPTH_TEST) {
                cap = GL_DEPTH_TEST;
                cbit = MSYS_GLC_DEPTH_TEST;
                cslot = &g_gl_cache.depth_test;
                sslot = &st->depth_test;
            } else if (sbit == MSYS_GLS_STENCIL_TEST) {
                cap = GL_STENCIL_TEST;
                cbit = MSYS_GLC_STENCIL_TEST;
                cslot = &g_gl_cache.stencil_test;
                sslot = &st->stencil_test;
            } else if (sbit == MSYS_GLS_CULL_FACE) {
                cap = GL_CULL_FACE;
                cbit = MSYS_GLC_CULL_FACE;
                cslot = &g_gl_cache.cull_face;
                sslot = &st->cull_face;
            } else if (sbit == MSYS_GLS_SRGB) {
                cap = GL_FRAMEBUFFER_SRGB;
                cbit = MSYS_GLC_SRGB;
                cslot = &g_gl_cache.srgb;
                sslot = &st->srgb;
            } else if (sbit == MSYS_GLS_RASTERIZER_DISCARD) {
                cap = GL_RASTERIZER_DISCARD;
                cbit = MSYS_GLC_RASTERIZER_DISCARD;
                cslot = &g_gl_cache.rasterizer_discard;
                sslot = &st->rasterizer_discard;
            }
            if (active && (g_gl_cache.valid_mask & cbit) != 0u) {
                *sslot = *cslot;
                if (sbit == MSYS_GLS_BLEND) st->blend_indexed = 0u;
            } else if (sbit == MSYS_GLS_BLEND &&
                       g_gl.IsEnabledi && g_gl.Enablei && g_gl.Disablei &&
                       msys_should_save_indexed(MSYS_GLS_BLEND, force_indexed)) {
                int cnt = msys_state_draw_buffer_count();
                int all_eq = 1;
                for (int bi = 0; bi < cnt; bi++) {
                    GLboolean bv = g_gl.IsEnabledi(GL_BLEND, (GLuint)bi) ? GL_TRUE : GL_FALSE;
                    st->blend_i[bi] = bv;
                    if (bi > 0 && bv != st->blend_i[0]) all_eq = 0;
                }
                st->blend_indexed = 1u;
                st->blend_buffer_count = cnt;
                *sslot = st->blend_i[0];
                int covers_all_hw = (g_gl.hw_draw_buffer_count > 0 && g_gl.hw_draw_buffer_count <= cnt);
                if (active && all_eq && covers_all_hw) {
                    *cslot = st->blend_i[0];
                    g_gl_cache.valid_mask |= cbit;
                }
            } else {
                GLboolean v = (sbit == MSYS_GLS_SCISSOR_TEST)
                    ? msys_scissor_is_enabled()
                    : ((g_gl.IsEnabled && g_gl.IsEnabled(cap)) ? GL_TRUE : GL_FALSE);
                *sslot = v;
                if (sbit == MSYS_GLS_BLEND) st->blend_indexed = 0u;
                if (active) {
                    *cslot = v;
                    g_gl_cache.valid_mask |= cbit;
                }
            }
            break;
        }
        case MSYS_GLS_BLEND_FUNC: {
            if (active && (g_gl_cache.valid_mask & MSYS_GLC_BLEND_FUNC) != 0u) {
                st->blend_src_rgb = (GLint)g_gl_cache.blend_src;
                st->blend_dst_rgb = (GLint)g_gl_cache.blend_dst;
                st->blend_src_a = (GLint)g_gl_cache.blend_src_alpha;
                st->blend_dst_a = (GLint)g_gl_cache.blend_dst_alpha;
                st->blend_func_indexed = 0u;
            } else if (msys_has_indexed_blend_func() &&
                       msys_should_save_indexed(MSYS_GLS_BLEND_FUNC, force_indexed)) {
                int cnt = g_gl.draw_buffer_count;
                if (cnt > MSYS_GL_MAX_DRAW_BUFFERS) cnt = MSYS_GL_MAX_DRAW_BUFFERS;
                int all_eq = 1;
                for (int bi = 0; bi < cnt; bi++) {
                    GLint sr = (GLint)GL_ONE, dr = (GLint)GL_ZERO;
                    GLint sa = (GLint)GL_ONE, da = (GLint)GL_ZERO;
                    g_gl.GetIntegeri_v(GL_BLEND_SRC_RGB, (GLuint)bi, &sr);
                    g_gl.GetIntegeri_v(GL_BLEND_DST_RGB, (GLuint)bi, &dr);
                    g_gl.GetIntegeri_v(GL_BLEND_SRC_ALPHA, (GLuint)bi, &sa);
                    g_gl.GetIntegeri_v(GL_BLEND_DST_ALPHA, (GLuint)bi, &da);
                    st->blend_src_rgb_i[bi] = sr;
                    st->blend_dst_rgb_i[bi] = dr;
                    st->blend_src_a_i[bi] = sa;
                    st->blend_dst_a_i[bi] = da;
                    if (bi > 0 && (sr != st->blend_src_rgb_i[0] || dr != st->blend_dst_rgb_i[0] ||
                                   sa != st->blend_src_a_i[0] || da != st->blend_dst_a_i[0])) {
                        all_eq = 0;
                    }
                }
                st->blend_func_indexed = 1u;
                st->draw_buffer_count = cnt;
                st->blend_src_rgb = st->blend_src_rgb_i[0];
                st->blend_dst_rgb = st->blend_dst_rgb_i[0];
                st->blend_src_a = st->blend_src_a_i[0];
                st->blend_dst_a = st->blend_dst_a_i[0];
                int covers_all_hw = (g_gl.hw_draw_buffer_count > 0 && g_gl.hw_draw_buffer_count <= cnt);
                if (active && all_eq && covers_all_hw &&
                    st->blend_src_rgb >= 0 && st->blend_dst_rgb >= 0 &&
                    st->blend_src_a >= 0 && st->blend_dst_a >= 0) {
                    g_gl_cache.blend_src = (GLenum)st->blend_src_rgb;
                    g_gl_cache.blend_dst = (GLenum)st->blend_dst_rgb;
                    g_gl_cache.blend_src_alpha = (GLenum)st->blend_src_a;
                    g_gl_cache.blend_dst_alpha = (GLenum)st->blend_dst_a;
                    g_gl_cache.valid_mask |= MSYS_GLC_BLEND_FUNC;
                }
            } else {
                GLint sr = (GLint)GL_ONE, dr = (GLint)GL_ZERO;
                GLint sa = (GLint)GL_ONE, da = (GLint)GL_ZERO;
                if (g_gl.GetIntegerv) {
                    g_gl.GetIntegerv(GL_BLEND_SRC_RGB, &sr);
                    g_gl.GetIntegerv(GL_BLEND_DST_RGB, &dr);
                    g_gl.GetIntegerv(GL_BLEND_SRC_ALPHA, &sa);
                    g_gl.GetIntegerv(GL_BLEND_DST_ALPHA, &da);
                }
                st->blend_func_indexed = 0u;
                st->blend_src_rgb = sr;
                st->blend_dst_rgb = dr;
                st->blend_src_a = sa;
                st->blend_dst_a = da;
                if (active && sr >= 0 && dr >= 0 && sa >= 0 && da >= 0) {
                    g_gl_cache.blend_src = (GLenum)sr;
                    g_gl_cache.blend_dst = (GLenum)dr;
                    g_gl_cache.blend_src_alpha = (GLenum)sa;
                    g_gl_cache.blend_dst_alpha = (GLenum)da;
                    g_gl_cache.valid_mask |= MSYS_GLC_BLEND_FUNC;
                }
            }
            break;
        }
        case MSYS_GLS_BLEND_EQ: {
            if (active && (g_gl_cache.valid_mask & MSYS_GLC_BLEND_EQ) != 0u) {
                st->blend_eq_rgb = (GLint)g_gl_cache.blend_eq_rgb;
                st->blend_eq_a = (GLint)g_gl_cache.blend_eq_alpha;
                st->blend_eq_indexed = 0u;
            } else if (msys_has_indexed_blend_eq() &&
                       msys_should_save_indexed(MSYS_GLS_BLEND_EQ, force_indexed)) {
                int cnt = g_gl.draw_buffer_count;
                if (cnt > MSYS_GL_MAX_DRAW_BUFFERS) cnt = MSYS_GL_MAX_DRAW_BUFFERS;
                int all_eq = 1;
                for (int bi = 0; bi < cnt; bi++) {
                    GLint er = (GLint)GL_FUNC_ADD, ea = (GLint)GL_FUNC_ADD;
                    g_gl.GetIntegeri_v(GL_BLEND_EQUATION_RGB, (GLuint)bi, &er);
                    g_gl.GetIntegeri_v(GL_BLEND_EQUATION_ALPHA, (GLuint)bi, &ea);
                    st->blend_eq_rgb_i[bi] = er;
                    st->blend_eq_a_i[bi] = ea;
                    if (bi > 0 && (er != st->blend_eq_rgb_i[0] || ea != st->blend_eq_a_i[0])) {
                        all_eq = 0;
                    }
                }
                st->blend_eq_indexed = 1u;
                st->draw_buffer_count = cnt;
                st->blend_eq_rgb = st->blend_eq_rgb_i[0];
                st->blend_eq_a = st->blend_eq_a_i[0];
                int covers_all_hw = (g_gl.hw_draw_buffer_count > 0 && g_gl.hw_draw_buffer_count <= cnt);
                if (active && all_eq && covers_all_hw && st->blend_eq_rgb > 0 && st->blend_eq_a > 0) {
                    g_gl_cache.blend_eq_rgb = (GLenum)st->blend_eq_rgb;
                    g_gl_cache.blend_eq_alpha = (GLenum)st->blend_eq_a;
                    g_gl_cache.valid_mask |= MSYS_GLC_BLEND_EQ;
                }
            } else {
                GLint er = (GLint)GL_FUNC_ADD, ea = (GLint)GL_FUNC_ADD;
                if (g_gl.GetIntegerv) {
                    g_gl.GetIntegerv(GL_BLEND_EQUATION_RGB, &er);
                    if (g_gl.BlendEquationSeparate) {
                        g_gl.GetIntegerv(GL_BLEND_EQUATION_ALPHA, &ea);
                    } else {
                        ea = er;
                    }
                }
                st->blend_eq_indexed = 0u;
                st->blend_eq_rgb = er;
                st->blend_eq_a = ea;
                if (active && er > 0 && ea > 0) {
                    g_gl_cache.blend_eq_rgb = (GLenum)er;
                    g_gl_cache.blend_eq_alpha = (GLenum)ea;
                    g_gl_cache.valid_mask |= MSYS_GLC_BLEND_EQ;
                }
            }
            break;
        }
        case MSYS_GLS_DEPTH_MASK: {
            if (active && (g_gl_cache.valid_mask & MSYS_GLC_DEPTH_MASK) != 0u) {
                st->depth_mask = g_gl_cache.depth_mask;
            } else {
                GLboolean dm = GL_TRUE;
                if (g_gl.GetBooleanv) g_gl.GetBooleanv(GL_DEPTH_WRITEMASK, &dm);
                dm = dm ? GL_TRUE : GL_FALSE;
                st->depth_mask = dm;
                if (active) {
                    g_gl_cache.depth_mask = dm;
                    g_gl_cache.valid_mask |= MSYS_GLC_DEPTH_MASK;
                }
            }
            break;
        }
        case MSYS_GLS_DEPTH_FUNC: {
            if (active && (g_gl_cache.valid_mask & MSYS_GLC_DEPTH_FUNC) != 0u) {
                st->depth_func = (GLint)g_gl_cache.depth_func;
            } else {
                GLint df = 0;
                if (g_gl.GetIntegerv) g_gl.GetIntegerv(GL_DEPTH_FUNC, &df);
                st->depth_func = df;
                if (active && df > 0) {
                    g_gl_cache.depth_func = (GLenum)df;
                    g_gl_cache.valid_mask |= MSYS_GLC_DEPTH_FUNC;
                }
            }
            break;
        }
        case MSYS_GLS_COLOR_MASK: {
            if (active && (g_gl_cache.valid_mask & MSYS_GLC_COLOR_MASK) != 0u) {
                uint8_t cm = g_gl_cache.color_mask;
                st->color_mask[0] = (cm & 1u) ? GL_TRUE : GL_FALSE;
                st->color_mask[1] = (cm & 2u) ? GL_TRUE : GL_FALSE;
                st->color_mask[2] = (cm & 4u) ? GL_TRUE : GL_FALSE;
                st->color_mask[3] = (cm & 8u) ? GL_TRUE : GL_FALSE;
                st->color_mask_indexed = 0u;
            } else if (msys_has_indexed_color_mask() &&
                       msys_should_save_indexed(MSYS_GLS_COLOR_MASK, force_indexed)) {
                int cnt = msys_state_draw_buffer_count();
                int all_eq = 1;
                for (int bi = 0; bi < cnt; bi++) {
                    GLboolean cm[4] = { GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE };
                    g_gl.GetBooleani_v(GL_COLOR_WRITEMASK, (GLuint)bi, cm);
                    for (int k = 0; k < 4; k++) {
                        st->color_mask_i[bi][k] = cm[k] ? GL_TRUE : GL_FALSE;
                        if (bi > 0 && st->color_mask_i[bi][k] != st->color_mask_i[0][k]) {
                            all_eq = 0;
                        }
                    }
                }
                st->color_mask_indexed = 1u;
                st->color_mask_buffer_count = cnt;
                for (int k = 0; k < 4; k++) st->color_mask[k] = st->color_mask_i[0][k];
                int covers_all_hw = (g_gl.hw_draw_buffer_count > 0 && g_gl.hw_draw_buffer_count <= cnt);
                if (active && all_eq && covers_all_hw) {
                    g_gl_cache.color_mask = msys_pack_color_mask(
                        st->color_mask[0], st->color_mask[1], st->color_mask[2], st->color_mask[3]
                    );
                    g_gl_cache.valid_mask |= MSYS_GLC_COLOR_MASK;
                }
            } else {
                GLboolean cm[4] = { GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE };
                if (g_gl.GetBooleanv) g_gl.GetBooleanv(GL_COLOR_WRITEMASK, cm);
                for (int k = 0; k < 4; k++) st->color_mask[k] = cm[k] ? GL_TRUE : GL_FALSE;
                st->color_mask_indexed = 0u;
                if (active) {
                    g_gl_cache.color_mask = msys_pack_color_mask(cm[0], cm[1], cm[2], cm[3]);
                    g_gl_cache.valid_mask |= MSYS_GLC_COLOR_MASK;
                }
            }
            break;
        }
        case MSYS_GLS_ALPHA_TEST: {
            st->alpha_test_checked = GL_FALSE;
            st->alpha_test = GL_FALSE;
            if (g_gl.alpha_test_supported > 0) {
                if (active && (g_gl_cache.valid_mask & MSYS_GLC_ALPHA_TEST) != 0u) {
                    st->alpha_test_checked = GL_TRUE;
                    st->alpha_test = g_gl_cache.alpha_test;
                } else if (g_gl.IsEnabled) {
                    GLboolean at = g_gl.IsEnabled(GL_ALPHA_TEST) ? GL_TRUE : GL_FALSE;
                    st->alpha_test_checked = GL_TRUE;
                    st->alpha_test = at;
                    if (active) {
                        g_gl_cache.alpha_test = at;
                        g_gl_cache.valid_mask |= MSYS_GLC_ALPHA_TEST;
                    }
                }
            }
            break;
        }
        default:
            return;
    }
    st->saved_mask |= sbit;
}

static void msys_state_save_slot(uint64_t sbit) {
    msys_state_save_slot_ex(sbit, 0);
}

static void msys_state_save_ubo_slot(uint32_t binding) {
    if (g_state_depth <= 0 || g_state_overflow > 0 || !g_gl.ready || binding >= (uint32_t)MSYS_GL_UBO_SLOTS) return;
    MsysGlState *st = msys_state_at(g_state_depth - 1);
    uint16_t bit = (uint16_t)(1u << binding);
    if ((st->ubo_saved_mask & bit) != 0u) return;
    int active = msys_cache_active();
    if (active && (g_gl_cache.ubo_valid_mask & bit) != 0u) {
        st->ubo_buf[binding] = (GLint)g_gl_cache.ubo_buf[binding];
        st->ubo_start[binding] = g_gl_cache.ubo_start[binding];
        st->ubo_size[binding] = g_gl_cache.ubo_size[binding];
        st->ubo_saved_mask = (uint16_t)(st->ubo_saved_mask | bit);
        return;
    }
    st->ubo_buf[binding] = 0;
    st->ubo_start[binding] = 0;
    st->ubo_size[binding] = 0;
    if (g_gl.GetIntegeri_v) {
        g_gl.GetIntegeri_v(GL_UNIFORM_BUFFER_BINDING, (GLuint)binding, &st->ubo_buf[binding]);
        if (g_gl.GetInteger64i_v) {
            g_gl.GetInteger64i_v(GL_UNIFORM_BUFFER_START, (GLuint)binding, &st->ubo_start[binding]);
            g_gl.GetInteger64i_v(GL_UNIFORM_BUFFER_SIZE, (GLuint)binding, &st->ubo_size[binding]);
        }
        if (active) {
            g_gl_cache.ubo_buf[binding] = msys_u32_id(st->ubo_buf[binding]);
            g_gl_cache.ubo_start[binding] = st->ubo_start[binding];
            g_gl_cache.ubo_size[binding] = st->ubo_size[binding];
            g_gl_cache.ubo_valid_mask = (uint16_t)(g_gl_cache.ubo_valid_mask | bit);
        }
    }
    st->ubo_saved_mask = (uint16_t)(st->ubo_saved_mask | bit);
}

static void msys_cache_use_program(GLuint prog) {
    if (!g_gl.ready || !g_gl.UseProgram) return;
    int active = msys_cache_active();
    if (g_state_depth > 0) msys_state_save_slot(MSYS_GLS_PROGRAM);
    if (active &&
        (g_gl_cache.valid_mask & MSYS_GLC_PROGRAM) != 0u &&
        g_gl_cache.program == prog) {
        g_gl_cache.calls_saved++;
        return;
    }
    g_gl.UseProgram(prog);
    g_gl_cache.calls_issued++;
    if (active) {
        g_gl_cache.program = prog;
        g_gl_cache.valid_mask |= MSYS_GLC_PROGRAM;
    } else if (g_state_depth == 0 && g_host_gl_shadow != NULL &&
               g_host_gl_shadow->magic == MSYS_HOST_GL_SHADOW_MAGIC) {
        g_host_gl_shadow->program = (uint32_t)prog;
    }
    msys_state_mark_dirty(MSYS_GLS_PROGRAM);
}

static GLuint msys_cache_current_program(void) {
    if (msys_cache_active() && (g_gl_cache.valid_mask & MSYS_GLC_PROGRAM) != 0u) {
        return g_gl_cache.program;
    }
    GLint prev = 0;
    if (g_gl.GetIntegerv) g_gl.GetIntegerv(GL_CURRENT_PROGRAM, &prev);
    return msys_u32_id(prev);
}

static void msys_cache_bind_vao(GLuint vao) {
    if (!g_gl.ready || !g_gl.BindVertexArray) return;
    int active = msys_cache_active();
    if (g_state_depth > 0) msys_state_save_slot(MSYS_GLS_VAO);
    if (active &&
        (g_gl_cache.valid_mask & MSYS_GLC_VAO) != 0u &&
        g_gl_cache.vao == vao) {
        g_gl_cache.calls_saved++;
        return;
    }
    g_gl.BindVertexArray(vao);
    g_gl_cache.calls_issued++;
    /* GL_ELEMENT_ARRAY_BUFFER binding is per-VAO state; hit immutable owned-VAO EBO when known. */
    const MsysOwnedVaoEbo *ve = (vao != 0u && msys_owned_vao_is_marked(vao))
        ? &g_owned_vao_ebo[vao & (MSYS_OWNED_VAO_CACHE_SLOTS - 1u)]
        : NULL;
    if (active && ve != NULL && ve->vao == vao && ve->ebo != 0u) {
        g_gl_cache.element_buf = ve->ebo;
        g_gl_cache.valid_mask |= MSYS_GLC_ELEMENT_BUF;
    } else {
        g_gl_cache.valid_mask &= ~MSYS_GLC_ELEMENT_BUF;
    }
    if (active) {
        g_gl_cache.vao = vao;
        g_gl_cache.valid_mask |= MSYS_GLC_VAO;
    } else if (g_state_depth == 0 && g_host_gl_shadow != NULL &&
               g_host_gl_shadow->magic == MSYS_HOST_GL_SHADOW_MAGIC) {
        g_host_gl_shadow->vao = (uint32_t)vao;
        if (vao == 0u) {
            g_host_gl_shadow->element_buf = 0u;
            g_host_gl_shadow->valid_flags |= MSYS_HGL_VALID_ELEMENT_BUF;
        } else {
            g_host_gl_shadow->valid_flags &= ~MSYS_HGL_VALID_ELEMENT_BUF;
        }
    }
    msys_state_mark_dirty(MSYS_GLS_VAO);
}

static void msys_cache_bind_buffer(GLenum target, GLuint buf) {
    if (!g_gl.ready || !g_gl.BindBuffer) return;
    int active = msys_cache_active();
    uint64_t cbit = 0ull;
    uint64_t sbit = 0ull;
    GLuint *slot = NULL;
    if (target == GL_ARRAY_BUFFER) {
        cbit = MSYS_GLC_ARRAY_BUF;
        sbit = MSYS_GLS_ARRAY_BUF;
        slot = &g_gl_cache.array_buf;
    } else if (target == GL_ELEMENT_ARRAY_BUFFER) {
        cbit = MSYS_GLC_ELEMENT_BUF;
        slot = &g_gl_cache.element_buf;
        if (g_state_depth > 0 && g_state_overflow == 0) {
            MsysGlState *st = msys_state_at(g_state_depth - 1);
            msys_state_save_slot(MSYS_GLS_VAO);
            GLuint cur_vao = msys_u32_id(st->vao);
            if (active && (g_gl_cache.valid_mask & MSYS_GLC_VAO) != 0u) {
                cur_vao = g_gl_cache.vao;
            } else if (g_gl.GetIntegerv && (st->dirty_mask & MSYS_GLS_VAO) != 0u) {
                GLint v = 0;
                g_gl.GetIntegerv(GL_VERTEX_ARRAY_BINDING, &v);
                cur_vao = msys_u32_id(v);
            }
            if (cur_vao == msys_u32_id(st->vao) && (cur_vao != 0u || !g_gl.is_core_profile)) {
                sbit = MSYS_GLS_ELEMENT_BUF;
            }
        }
    } else if (target == GL_UNIFORM_BUFFER) {
        cbit = MSYS_GLC_UBO_GENERIC;
        sbit = MSYS_GLS_UBO_GENERIC;
        slot = &g_gl_cache.ubo_generic;
    } else if (target == GL_PIXEL_UNPACK_BUFFER) {
        cbit = MSYS_GLC_UNPACK_BUF;
        sbit = MSYS_GLS_UNPACK_BUF;
        slot = &g_gl_cache.unpack_buf;
    } else if (target == GL_DRAW_INDIRECT_BUFFER) {
        cbit = MSYS_GLC_DRAW_INDIRECT_BUF;
        sbit = MSYS_GLS_DRAW_INDIRECT_BUF;
        slot = &g_gl_cache.draw_indirect_buf;
    } else if (target == GL_COPY_READ_BUFFER) {
        cbit = MSYS_GLC_COPY_READ_BUF;
        sbit = MSYS_GLS_COPY_READ_BUF;
        slot = &g_gl_cache.copy_read_buf;
    } else if (target == GL_COPY_WRITE_BUFFER) {
        cbit = MSYS_GLC_COPY_WRITE_BUF;
        sbit = MSYS_GLS_COPY_WRITE_BUF;
        slot = &g_gl_cache.copy_write_buf;
    }
    if (sbit != 0ull && g_state_depth > 0) msys_state_save_slot(sbit);
    if (cbit != 0ull && active &&
        (g_gl_cache.valid_mask & cbit) != 0ull &&
        *slot == buf) {
        g_gl_cache.calls_saved++;
        return;
    }
    g_gl.BindBuffer(target, buf);
    if (cbit != 0ull) {
        g_gl_cache.calls_issued++;
        if (active || cbit == MSYS_GLC_DRAW_INDIRECT_BUF || cbit == MSYS_GLC_UBO_GENERIC) {
            *slot = buf;
            g_gl_cache.valid_mask |= cbit;
        }
        if (cbit == MSYS_GLC_ELEMENT_BUF) {
            GLuint cur_v = active && (g_gl_cache.valid_mask & MSYS_GLC_VAO) != 0ull ? g_gl_cache.vao : 0u;
            if (cur_v != 0u && msys_owned_vao_is_marked(cur_v)) {
                MsysOwnedVaoEbo *ve = &g_owned_vao_ebo[cur_v & (MSYS_OWNED_VAO_CACHE_SLOTS - 1u)];
                if (ve->vao == cur_v && ve->ebo != 0u && ve->ebo != buf) {
                    msys_owned_vao_unregister(cur_v);
                }
            }
        }
        if (!active && cbit != MSYS_GLC_DRAW_INDIRECT_BUF && cbit != MSYS_GLC_UBO_GENERIC) {
            if (g_state_depth == 0 && g_host_gl_shadow != NULL &&
                g_host_gl_shadow->magic == MSYS_HOST_GL_SHADOW_MAGIC) {
                if (cbit == MSYS_GLC_ARRAY_BUF) {
                    g_host_gl_shadow->array_buf = (uint32_t)buf;
                } else if (cbit == MSYS_GLC_ELEMENT_BUF) {
                    g_host_gl_shadow->element_buf = (uint32_t)buf;
                    g_host_gl_shadow->valid_flags |= MSYS_HGL_VALID_ELEMENT_BUF;
                }
            }
        }
    }
    if (sbit != 0ull) msys_state_mark_dirty(sbit);
}

static void msys_cache_active_texture(uint32_t unit) {
    if (!g_gl.ready || !g_gl.ActiveTexture || !msys_tex_unit_valid(unit)) return;
    int active = msys_cache_active();
    if (g_state_depth > 0) msys_state_save_slot(MSYS_GLS_ACTIVE_UNIT);
    if (active &&
        (g_gl_cache.valid_mask & MSYS_GLC_ACTIVE_UNIT) != 0u &&
        g_gl_cache.active_unit == unit) {
        g_gl_cache.calls_saved++;
        return;
    }
    g_gl.ActiveTexture(GL_TEXTURE0 + (GLenum)unit);
    g_gl_cache.calls_issued++;
    if (active) {
        g_gl_cache.active_unit = unit;
        g_gl_cache.valid_mask |= MSYS_GLC_ACTIVE_UNIT;
    } else if (g_state_depth == 0 && g_host_gl_shadow != NULL &&
               g_host_gl_shadow->magic == MSYS_HOST_GL_SHADOW_MAGIC) {
        if (unit < (uint32_t)MSYS_GL_TEX_UNITS) {
            g_host_gl_shadow->c_active_override = (int32_t)unit;
        }
    }
    msys_state_mark_dirty(MSYS_GLS_ACTIVE_UNIT);
}

static GLuint msys_cache_peek_u32(uint64_t cbit, GLenum pname, GLuint *slot) {
    int active = msys_cache_active();
    if ((active || cbit == MSYS_GLC_DRAW_INDIRECT_BUF || cbit == MSYS_GLC_UBO_GENERIC) &&
        (g_gl_cache.valid_mask & cbit) != 0ull) {
        return *slot;
    }
    if (!active && g_state_depth == 0 && g_host_gl_shadow != NULL &&
        g_host_gl_shadow->magic == MSYS_HOST_GL_SHADOW_MAGIC) {
        const uint32_t vf = g_host_gl_shadow->valid_flags;
        if (cbit == MSYS_GLC_PROGRAM && (vf & MSYS_HGL_VALID_PROGRAM) != 0u) {
            return (GLuint)g_host_gl_shadow->program;
        }
    }
    GLint v = 0;
    if (g_gl.GetIntegerv) {
        g_gl.GetIntegerv(pname, &v);
    }
    GLuint id = msys_u32_id(v);
    if (active && g_gl.GetIntegerv) {
        *slot = id;
        g_gl_cache.valid_mask |= cbit;
    }
    return id;
}

static uint32_t msys_cache_peek_active_unit(void) {
    int active = msys_cache_active();
    if (active && (g_gl_cache.valid_mask & MSYS_GLC_ACTIVE_UNIT) != 0u) {
        return g_gl_cache.active_unit;
    }
    if (!active && g_state_depth == 0 && g_host_gl_shadow != NULL &&
        g_host_gl_shadow->magic == MSYS_HOST_GL_SHADOW_MAGIC &&
        (g_host_gl_shadow->valid_flags & MSYS_HGL_VALID_TEX0_11) != 0u) {
        int32_t ov = g_host_gl_shadow->c_active_override;
        uint32_t au = (ov >= 0 && ov < (int32_t)MSYS_GL_TEX_UNITS)
            ? (uint32_t)ov
            : g_host_gl_shadow->active_unit;
        if (au < (uint32_t)MSYS_GL_TEX_UNITS) {
            return au;
        }
    }
    GLint v = (GLint)GL_TEXTURE0;
    if (g_gl.GetIntegerv) {
        g_gl.GetIntegerv(GL_ACTIVE_TEXTURE, &v);
    }
    if (v < (GLint)GL_TEXTURE0) {
        v = (GLint)GL_TEXTURE0;
    }
    uint32_t unit = (uint32_t)(v - (GLint)GL_TEXTURE0);
    if (active && g_gl.GetIntegerv) {
        g_gl_cache.active_unit = unit;
        g_gl_cache.valid_mask |= MSYS_GLC_ACTIVE_UNIT;
    }
    return unit;
}

static GLuint msys_cache_peek_active_tex2d(void) {
    int active = msys_cache_active();
    uint32_t unit = 0u;
    if (active) {
        unit = msys_cache_peek_active_unit();
        if (unit < (uint32_t)MSYS_GL_TEX_UNITS) {
            uint32_t bit = 1u << unit;
            if ((g_gl_cache.tex2d_valid_mask & bit) != 0u) {
                return g_gl_cache.tex2d[unit];
            }
        }
    } else if (g_state_depth == 0 && g_host_gl_shadow != NULL &&
               g_host_gl_shadow->magic == MSYS_HOST_GL_SHADOW_MAGIC &&
               (g_host_gl_shadow->valid_flags & MSYS_HGL_VALID_TEX0_11) != 0u) {
        unit = msys_cache_peek_active_unit();
        if (unit < 12u) {
            uint32_t bit = 1u << unit;
            return ((g_host_gl_shadow->c_tex2d_mask & bit) != 0u)
                ? (GLuint)g_host_gl_shadow->c_tex2d[unit]
                : (GLuint)g_host_gl_shadow->tex2d[unit];
        } else if (unit < (uint32_t)MSYS_GL_TEX_UNITS) {
            uint32_t bit = 1u << unit;
            if ((g_gl_cache.tex2d_valid_mask & bit) != 0u) {
                return g_gl_cache.tex2d[unit];
            }
        }
    }
    GLint v = 0;
    if (g_gl.GetIntegerv) {
        g_gl.GetIntegerv(GL_TEXTURE_BINDING_2D, &v);
    }
    GLuint id = msys_u32_id(v);
    if (active && g_gl.GetIntegerv && unit < (uint32_t)MSYS_GL_TEX_UNITS) {
        uint32_t bit = 1u << unit;
        g_gl_cache.tex2d[unit] = id;
        g_gl_cache.tex2d_valid_mask |= bit;
    }
    return id;
}

static GLuint msys_cache_peek_active_tex2d_array(void) {
    int active = msys_cache_active();
    uint32_t unit = 0u;
    if (active) {
        unit = msys_cache_peek_active_unit();
        if (unit < (uint32_t)MSYS_GL_TEX_UNITS) {
            uint32_t bit = 1u << unit;
            if ((g_gl_cache.tex2d_array_valid_mask & bit) != 0u) {
                return g_gl_cache.tex2d_array[unit];
            }
        }
    }
    GLint v = 0;
    if (g_gl.GetIntegerv) {
        g_gl.GetIntegerv(GL_TEXTURE_BINDING_2D_ARRAY, &v);
    }
    GLuint id = msys_u32_id(v);
    if (active && g_gl.GetIntegerv && unit < (uint32_t)MSYS_GL_TEX_UNITS) {
        uint32_t bit = 1u << unit;
        g_gl_cache.tex2d_array[unit] = id;
        g_gl_cache.tex2d_array_valid_mask |= bit;
    }
    return id;
}

static void msys_cache_bind_fbo(GLuint fbo) {
    if (!g_gl.ready || !g_gl.BindFramebuffer) return;
    int active = msys_cache_active();
    if (g_state_depth > 0) {
        msys_state_save_slot(MSYS_GLS_DRAW_FBO);
        msys_state_save_slot(MSYS_GLS_READ_FBO);
    }
    const uint64_t both = MSYS_GLC_DRAW_FBO | MSYS_GLC_READ_FBO;
    if (active &&
        (g_gl_cache.valid_mask & both) == both &&
        g_gl_cache.fbo == fbo &&
        g_gl_cache.read_fbo == fbo) {
        g_gl_cache.calls_saved++;
        return;
    }
    g_gl.BindFramebuffer(GL_FRAMEBUFFER, fbo);
    g_gl_cache.calls_issued++;
    if (active) {
        g_gl_cache.fbo = fbo;
        g_gl_cache.read_fbo = fbo;
        g_gl_cache.valid_mask |= both;
    } else if (g_state_depth == 0 && g_host_gl_shadow != NULL &&
               g_host_gl_shadow->magic == MSYS_HOST_GL_SHADOW_MAGIC) {
        g_host_gl_shadow->draw_fbo = (uint32_t)fbo;
        g_host_gl_shadow->read_fbo = (uint32_t)fbo;
    }
    msys_state_mark_dirty(MSYS_GLS_DRAW_FBO | MSYS_GLS_READ_FBO);
}

static void msys_cache_viewport(GLint x, GLint y, GLsizei w, GLsizei h) {
    if (!g_gl.ready || (!msys_has_indexed_viewport() && !g_gl.Viewport)) return;
    int active = msys_cache_active();
    if (g_state_depth > 0) msys_state_save_slot(MSYS_GLS_VIEWPORT);
    GLfloat fx = (GLfloat)x;
    GLfloat fy = (GLfloat)y;
    GLfloat fw = (GLfloat)w;
    GLfloat fh = (GLfloat)h;
    if (active &&
        (g_gl_cache.valid_mask & MSYS_GLC_VIEWPORT) != 0ull &&
        g_gl_cache.viewport[0] == fx &&
        g_gl_cache.viewport[1] == fy &&
        g_gl_cache.viewport[2] == fw &&
        g_gl_cache.viewport[3] == fh) {
        g_gl_cache.calls_saved++;
        return;
    }
    msys_viewport_set(fx, fy, fw, fh);
    g_gl_cache.calls_issued++;
    if (active) {
        g_gl_cache.viewport[0] = fx;
        g_gl_cache.viewport[1] = fy;
        g_gl_cache.viewport[2] = fw;
        g_gl_cache.viewport[3] = fh;
        g_gl_cache.valid_mask |= MSYS_GLC_VIEWPORT;
    } else if (g_state_depth == 0 && g_host_gl_shadow != NULL &&
               g_host_gl_shadow->magic == MSYS_HOST_GL_SHADOW_MAGIC) {
        g_host_gl_shadow->viewport[0] = (int32_t)x;
        g_host_gl_shadow->viewport[1] = (int32_t)y;
        g_host_gl_shadow->viewport[2] = (int32_t)w;
        g_host_gl_shadow->viewport[3] = (int32_t)h;
    }
    msys_state_mark_dirty(MSYS_GLS_VIEWPORT);
}

static void msys_cache_set_cap(GLenum cap, GLboolean on) {
    if (!g_gl.ready) return;
    int active = msys_cache_active();
    uint64_t cbit = 0ull;
    uint64_t sbit = 0ull;
    GLboolean *slot = NULL;
    switch (cap) {
        case GL_BLEND:
            cbit = MSYS_GLC_BLEND_ENABLED;
            sbit = MSYS_GLS_BLEND;
            slot = &g_gl_cache.blend_enabled;
            break;
        case GL_DEPTH_TEST:
            cbit = MSYS_GLC_DEPTH_TEST;
            sbit = MSYS_GLS_DEPTH_TEST;
            slot = &g_gl_cache.depth_test;
            break;
        case GL_STENCIL_TEST:
            cbit = MSYS_GLC_STENCIL_TEST;
            sbit = MSYS_GLS_STENCIL_TEST;
            slot = &g_gl_cache.stencil_test;
            break;
        case GL_CULL_FACE:
            cbit = MSYS_GLC_CULL_FACE;
            sbit = MSYS_GLS_CULL_FACE;
            slot = &g_gl_cache.cull_face;
            break;
        case GL_SCISSOR_TEST:
            cbit = MSYS_GLC_SCISSOR_ENABLED;
            sbit = MSYS_GLS_SCISSOR_TEST;
            slot = &g_gl_cache.scissor_enabled;
            break;
        case GL_FRAMEBUFFER_SRGB:
            cbit = MSYS_GLC_SRGB;
            sbit = MSYS_GLS_SRGB;
            slot = &g_gl_cache.srgb;
            break;
        case GL_RASTERIZER_DISCARD:
            cbit = MSYS_GLC_RASTERIZER_DISCARD;
            sbit = MSYS_GLS_RASTERIZER_DISCARD;
            slot = &g_gl_cache.rasterizer_discard;
            break;
        default:
            break;
    }
    int tracked = (sbit != 0ull && g_state_depth > 0 && g_state_overflow == 0);
    int can_idx_blend = (sbit == MSYS_GLS_BLEND && msys_has_indexed_blend());
    int had_saved = 0;
    if (tracked) {
        const MsysGlState *pre = msys_state_at(g_state_depth - 1);
        had_saved = (pre->saved_mask & sbit) != 0ull ? 1 : 0;
        msys_state_save_slot_ex(sbit, 0);
    }
    GLboolean norm = on ? GL_TRUE : GL_FALSE;
    if (cbit != 0ull && active &&
        (g_gl_cache.valid_mask & cbit) != 0ull &&
        *slot == norm) {
        g_gl_cache.calls_saved++;
        return;
    }
    if (tracked && can_idx_blend) {
        const MsysGlState *st = msys_state_at(g_state_depth - 1);
        int cnt = st->blend_buffer_count;
        if (cnt > MSYS_GL_STATE_DRAW_BUFFERS) cnt = MSYS_GL_STATE_DRAW_BUFFERS;
        int covers_all_hw = (g_gl.hw_draw_buffer_count > 0 && g_gl.hw_draw_buffer_count <= cnt);
        if (st->blend_indexed && cnt > 1 && !covers_all_hw) {
            int changed_any = 0;
            for (int bi = 0; bi < cnt; bi++) {
                if (!had_saved && st->blend_i[bi] == norm) continue;
                if (norm) {
                    g_gl.Enablei(GL_BLEND, (GLuint)bi);
                } else {
                    g_gl.Disablei(GL_BLEND, (GLuint)bi);
                }
                g_gl_cache.calls_issued++;
                changed_any = 1;
            }
            g_gl_cache.valid_mask &= ~MSYS_GLC_BLEND_ENABLED;
            g_gl_cache.idx_blend_valid_mask = 0u;
            if (changed_any) {
                g_gl.indexed_dirty_mask |= MSYS_GLS_BLEND;
                msys_state_mark_dirty(MSYS_GLS_BLEND);
            }
            return;
        }
    }
    if (cap == GL_SCISSOR_TEST) {
        if (!msys_scissor_set(norm)) return;
    } else if (norm) {
        if (!g_gl.Enable) return;
        g_gl.Enable(cap);
    } else {
        if (!g_gl.Disable) return;
        g_gl.Disable(cap);
    }
    g_gl_cache.calls_issued++;
    if (cbit != 0u && active) {
        *slot = norm;
        g_gl_cache.valid_mask |= cbit;
    }
    if (sbit == MSYS_GLS_BLEND) {
        g_gl.indexed_dirty_mask &= ~MSYS_GLS_BLEND;
        g_gl_cache.idx_blend_valid_mask = 0u;
    }
    if (!active) msys_host_shadow_invalidate_bits(MSYS_HGL_VALID_CAPS);
    if (sbit != 0ull) msys_state_mark_dirty(sbit);
}

static void msys_cache_depth_mask(GLboolean on) {
    if (!g_gl.ready || !g_gl.DepthMask) return;
    int active = msys_cache_active();
    if (g_state_depth > 0) msys_state_save_slot(MSYS_GLS_DEPTH_MASK);
    GLboolean norm = on ? GL_TRUE : GL_FALSE;
    if (active &&
        (g_gl_cache.valid_mask & MSYS_GLC_DEPTH_MASK) != 0u &&
        g_gl_cache.depth_mask == norm) {
        g_gl_cache.calls_saved++;
        return;
    }
    g_gl.DepthMask(norm);
    g_gl_cache.calls_issued++;
    if (active) {
        g_gl_cache.depth_mask = norm;
        g_gl_cache.valid_mask |= MSYS_GLC_DEPTH_MASK;
    } else {
        msys_host_shadow_invalidate_bits(MSYS_HGL_VALID_CAPS);
    }
    msys_state_mark_dirty(MSYS_GLS_DEPTH_MASK);
}

static void msys_cache_depth_func(GLenum func) {
    if (!g_gl.ready || !g_gl.DepthFunc) return;
    int active = msys_cache_active();
    if (g_state_depth > 0) msys_state_save_slot(MSYS_GLS_DEPTH_FUNC);
    if (active &&
        (g_gl_cache.valid_mask & MSYS_GLC_DEPTH_FUNC) != 0u &&
        g_gl_cache.depth_func == func) {
        g_gl_cache.calls_saved++;
        return;
    }
    g_gl.DepthFunc(func);
    g_gl_cache.calls_issued++;
    if (active) {
        g_gl_cache.depth_func = func;
        g_gl_cache.valid_mask |= MSYS_GLC_DEPTH_FUNC;
    } else {
        msys_host_shadow_invalidate_bits(MSYS_HGL_VALID_CAPS);
    }
    msys_state_mark_dirty(MSYS_GLS_DEPTH_FUNC);
}

static void msys_cache_color_mask(GLboolean r, GLboolean g, GLboolean b, GLboolean a) {
    if (!g_gl.ready) return;
    int can_global = (g_gl.ColorMask != NULL);
    int can_idx = msys_has_indexed_color_mask();
    if (!can_global && !can_idx) return;
    int active = msys_cache_active();
    int tracked = (g_state_depth > 0 && g_state_overflow == 0);
    int had_saved = 0;
    if (tracked) {
        const MsysGlState *pre = msys_state_at(g_state_depth - 1);
        had_saved = (pre->saved_mask & MSYS_GLS_COLOR_MASK) != 0ull ? 1 : 0;
        msys_state_save_slot_ex(MSYS_GLS_COLOR_MASK, 0);
    }
    GLboolean nr = r ? GL_TRUE : GL_FALSE;
    GLboolean ng = g ? GL_TRUE : GL_FALSE;
    GLboolean nb = b ? GL_TRUE : GL_FALSE;
    GLboolean na = a ? GL_TRUE : GL_FALSE;
    uint8_t packed = msys_pack_color_mask(nr, ng, nb, na);
    if (active &&
        (g_gl_cache.valid_mask & MSYS_GLC_COLOR_MASK) != 0u &&
        g_gl_cache.color_mask == packed) {
        g_gl_cache.calls_saved++;
        return;
    }
    if (tracked && can_idx) {
        const MsysGlState *st = msys_state_at(g_state_depth - 1);
        int cnt = st->color_mask_buffer_count;
        if (cnt > MSYS_GL_STATE_DRAW_BUFFERS) cnt = MSYS_GL_STATE_DRAW_BUFFERS;
        int covers_all_hw = (g_gl.hw_draw_buffer_count > 0 && g_gl.hw_draw_buffer_count <= cnt);
        if (st->color_mask_indexed && cnt > 1 && !covers_all_hw) {
            int changed_any = 0;
            for (int bi = 0; bi < cnt; bi++) {
                if (!had_saved &&
                    st->color_mask_i[bi][0] == nr &&
                    st->color_mask_i[bi][1] == ng &&
                    st->color_mask_i[bi][2] == nb &&
                    st->color_mask_i[bi][3] == na) {
                    continue;
                }
                g_gl.ColorMaski((GLuint)bi, nr, ng, nb, na);
                g_gl_cache.calls_issued++;
                changed_any = 1;
            }
            g_gl_cache.valid_mask &= ~MSYS_GLC_COLOR_MASK;
            if (changed_any) {
                g_gl.indexed_dirty_mask |= MSYS_GLS_COLOR_MASK;
                msys_state_mark_dirty(MSYS_GLS_COLOR_MASK);
            }
            return;
        }
    }
    if (!can_global) return;
    g_gl.ColorMask(nr, ng, nb, na);
    g_gl_cache.calls_issued++;
    if (active) {
        g_gl_cache.color_mask = packed;
        g_gl_cache.valid_mask |= MSYS_GLC_COLOR_MASK;
    } else {
        msys_host_shadow_invalidate_bits(MSYS_HGL_VALID_CAPS);
    }
    g_gl.indexed_dirty_mask &= ~MSYS_GLS_COLOR_MASK;
    msys_state_mark_dirty(MSYS_GLS_COLOR_MASK);
}

static void msys_cache_color_mask_true_scoped(void) {
    if (!g_gl.ready || !msys_has_indexed_color_mask()) return;
    int active = msys_cache_active();
    int tracked = (g_state_depth > 0 && g_state_overflow == 0);
    int had_saved = 0;
    if (tracked) {
        const MsysGlState *pre = msys_state_at(g_state_depth - 1);
        had_saved = (pre->saved_mask & MSYS_GLS_COLOR_MASK) != 0ull ? 1 : 0;
        msys_state_save_slot_ex(MSYS_GLS_COLOR_MASK, 0);
    }
    if (active &&
        (g_gl_cache.valid_mask & MSYS_GLC_COLOR_MASK) != 0ull &&
        g_gl_cache.color_mask == 0x0Fu) {
        g_gl_cache.calls_saved++;
        return;
    }
    int cnt = msys_state_draw_buffer_count();
    const MsysGlState *st = tracked ? msys_state_at(g_state_depth - 1) : NULL;
    int use_saved = (!had_saved && st != NULL && st->color_mask_indexed && st->color_mask_buffer_count == cnt);
    int changed_any = 0;
    for (int bi = 0; bi < cnt; bi++) {
        GLboolean cm[4] = { GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE };
        if (use_saved) {
            cm[0] = st->color_mask_i[bi][0];
            cm[1] = st->color_mask_i[bi][1];
            cm[2] = st->color_mask_i[bi][2];
            cm[3] = st->color_mask_i[bi][3];
        } else {
            g_gl.GetBooleani_v(GL_COLOR_WRITEMASK, (GLuint)bi, cm);
        }
        if (!cm[0] || !cm[1] || !cm[2] || !cm[3]) {
            g_gl.ColorMaski((GLuint)bi, GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
            g_gl_cache.calls_issued++;
            changed_any = 1;
        }
    }
    int covers_all_hw = (g_gl.hw_draw_buffer_count > 0 && g_gl.hw_draw_buffer_count <= cnt);
    if (active && covers_all_hw) {
        g_gl_cache.color_mask = 0x0Fu;
        g_gl_cache.valid_mask |= MSYS_GLC_COLOR_MASK;
    } else if (changed_any) {
        g_gl_cache.valid_mask &= ~MSYS_GLC_COLOR_MASK;
    }
    if (changed_any) {
        if (covers_all_hw) {
            g_gl.indexed_dirty_mask &= ~MSYS_GLS_COLOR_MASK;
        } else {
            g_gl.indexed_dirty_mask |= MSYS_GLS_COLOR_MASK;
        }
        msys_state_mark_dirty(MSYS_GLS_COLOR_MASK);
    }
}

static void msys_cache_blend_eq_separate(GLenum mode_rgb, GLenum mode_alpha) {
    if (!g_gl.ready) return;
    int use_sep = (g_gl.BlendEquationSeparate != NULL);
    int can_global = use_sep || (g_gl.BlendEquation != NULL && mode_rgb == mode_alpha);
    int can_idx = msys_has_indexed_blend_eq() &&
        (g_gl.BlendEquationSeparatei != NULL || mode_rgb == mode_alpha);
    if (!can_global && !can_idx) {
        return;
    }
    int active = msys_cache_active();
    int tracked = (g_state_depth > 0 && g_state_overflow == 0);
    int had_saved = 0;
    if (tracked) {
        const MsysGlState *pre = msys_state_at(g_state_depth - 1);
        had_saved = (pre->saved_mask & MSYS_GLS_BLEND_EQ) != 0ull ? 1 : 0;
        msys_state_save_slot_ex(MSYS_GLS_BLEND_EQ, 0);
    }
    if (active &&
        (g_gl_cache.valid_mask & MSYS_GLC_BLEND_EQ) != 0u &&
        g_gl_cache.blend_eq_rgb == mode_rgb &&
        g_gl_cache.blend_eq_alpha == mode_alpha) {
        g_gl_cache.calls_saved++;
        return;
    }
    if (tracked && can_idx) {
        const MsysGlState *st = msys_state_at(g_state_depth - 1);
        int cnt = st->draw_buffer_count;
        if (cnt > MSYS_GL_MAX_DRAW_BUFFERS) cnt = MSYS_GL_MAX_DRAW_BUFFERS;
        if (st->blend_eq_indexed && cnt > 1 && g_gl.hw_draw_buffer_count > cnt &&
            msys_can_set_blend_eq_indexed_all(st->blend_eq_rgb_i, st->blend_eq_a_i, cnt)) {
            int changed_any = 0;
            for (int bi = 0; bi < cnt; bi++) {
                if (!had_saved &&
                    (GLenum)st->blend_eq_rgb_i[bi] == mode_rgb &&
                    (GLenum)st->blend_eq_a_i[bi] == mode_alpha) {
                    continue;
                }
                msys_set_blend_eq_indexed((GLuint)bi, mode_rgb, mode_alpha);
                g_gl_cache.calls_issued++;
                changed_any = 1;
            }
            g_gl_cache.valid_mask &= ~MSYS_GLC_BLEND_EQ;
            if (changed_any) {
                g_gl.indexed_dirty_mask |= MSYS_GLS_BLEND_EQ;
                msys_state_mark_dirty(MSYS_GLS_BLEND_EQ);
            }
            return;
        }
    }
    if (!can_global) return;
    if (use_sep) {
        g_gl.BlendEquationSeparate(mode_rgb, mode_alpha);
    } else {
        g_gl.BlendEquation(mode_rgb);
    }
    g_gl_cache.calls_issued++;
    if (active) {
        g_gl_cache.blend_eq_rgb = mode_rgb;
        g_gl_cache.blend_eq_alpha = mode_alpha;
        g_gl_cache.valid_mask |= MSYS_GLC_BLEND_EQ;
    }
    g_gl.indexed_dirty_mask &= ~MSYS_GLS_BLEND_EQ;
    msys_state_mark_dirty(MSYS_GLS_BLEND_EQ);
}

static void msys_cache_blend_eq_add_all_scoped(void) {
    if (!g_gl.ready || !msys_has_indexed_blend_eq()) return;
    int active = msys_cache_active();
    int tracked = (g_state_depth > 0 && g_state_overflow == 0);
    int had_saved = 0;
    if (tracked) {
        const MsysGlState *pre = msys_state_at(g_state_depth - 1);
        had_saved = (pre->saved_mask & MSYS_GLS_BLEND_EQ) != 0ull ? 1 : 0;
        msys_state_save_slot_ex(MSYS_GLS_BLEND_EQ, 0);
    }
    if (active &&
        (g_gl_cache.valid_mask & MSYS_GLC_BLEND_EQ) != 0ull &&
        g_gl_cache.blend_eq_rgb == GL_FUNC_ADD &&
        g_gl_cache.blend_eq_alpha == GL_FUNC_ADD) {
        g_gl_cache.calls_saved++;
        return;
    }
    int cnt = g_gl.draw_buffer_count;
    if (cnt > MSYS_GL_MAX_DRAW_BUFFERS) cnt = MSYS_GL_MAX_DRAW_BUFFERS;
    const MsysGlState *st = tracked ? msys_state_at(g_state_depth - 1) : NULL;
    int use_saved = (!had_saved && st != NULL && st->blend_eq_indexed && st->draw_buffer_count == cnt);
    GLint cur_rgb[MSYS_GL_MAX_DRAW_BUFFERS];
    GLint cur_a[MSYS_GL_MAX_DRAW_BUFFERS];
    for (int bi = 0; bi < cnt; bi++) {
        GLint er = (GLint)GL_FUNC_ADD;
        GLint ea = (GLint)GL_FUNC_ADD;
        if (use_saved) {
            er = st->blend_eq_rgb_i[bi];
            ea = st->blend_eq_a_i[bi];
        } else if (!active && g_gl.BlendEquationSeparatei != NULL) {
            er = 0;
            ea = 0;
        } else {
            g_gl.GetIntegeri_v(GL_BLEND_EQUATION_RGB, (GLuint)bi, &er);
            g_gl.GetIntegeri_v(GL_BLEND_EQUATION_ALPHA, (GLuint)bi, &ea);
        }
        cur_rgb[bi] = er;
        cur_a[bi] = ea;
    }
    if (!msys_can_set_blend_eq_indexed_all(cur_rgb, cur_a, cnt)) {
        msys_cache_blend_eq_separate(GL_FUNC_ADD, GL_FUNC_ADD);
        return;
    }
    int changed_any = 0;
    for (int bi = 0; bi < cnt; bi++) {
        if ((GLenum)cur_rgb[bi] != GL_FUNC_ADD || (GLenum)cur_a[bi] != GL_FUNC_ADD) {
            msys_set_blend_eq_indexed((GLuint)bi, GL_FUNC_ADD, GL_FUNC_ADD);
            g_gl_cache.calls_issued++;
            changed_any = 1;
        }
    }
    // Only mark the global cache uniform when every hardware draw buffer was covered.
    int covers_all_hw = (g_gl.hw_draw_buffer_count > 0 && g_gl.hw_draw_buffer_count <= cnt);
    if (active && covers_all_hw) {
        g_gl_cache.blend_eq_rgb = GL_FUNC_ADD;
        g_gl_cache.blend_eq_alpha = GL_FUNC_ADD;
        g_gl_cache.valid_mask |= MSYS_GLC_BLEND_EQ;
    } else if (changed_any) {
        g_gl_cache.valid_mask &= ~MSYS_GLC_BLEND_EQ;
    }
    if (changed_any) {
        if (covers_all_hw) {
            g_gl.indexed_dirty_mask &= ~MSYS_GLS_BLEND_EQ;
        } else {
            g_gl.indexed_dirty_mask |= MSYS_GLS_BLEND_EQ;
        }
        msys_state_mark_dirty(MSYS_GLS_BLEND_EQ);
    }
}

static void msys_cache_blend_func_separate(
    GLenum src_rgb, GLenum dst_rgb,
    GLenum src_alpha, GLenum dst_alpha,
    int allow_legacy_fallback
) {
    if (!g_gl.ready) return;
    int use_sep = (g_gl.BlendFuncSeparate != NULL);
    int can_global = use_sep || (allow_legacy_fallback && g_gl.BlendFunc != NULL &&
                                 src_rgb == src_alpha && dst_rgb == dst_alpha);
    int can_idx = msys_has_indexed_blend_func();
    if (!can_global && !can_idx) {
        return;
    }
    int active = msys_cache_active();
    int tracked = (g_state_depth > 0 && g_state_overflow == 0);
    int had_saved = 0;
    if (tracked) {
        const MsysGlState *pre = msys_state_at(g_state_depth - 1);
        had_saved = (pre->saved_mask & MSYS_GLS_BLEND_FUNC) != 0ull ? 1 : 0;
        msys_state_save_slot_ex(MSYS_GLS_BLEND_FUNC, 0);
    }
    if (active &&
        (g_gl_cache.valid_mask & MSYS_GLC_BLEND_FUNC) != 0u &&
        g_gl_cache.blend_src == src_rgb &&
        g_gl_cache.blend_dst == dst_rgb &&
        g_gl_cache.blend_src_alpha == src_alpha &&
        g_gl_cache.blend_dst_alpha == dst_alpha) {
        g_gl_cache.calls_saved++;
        return;
    }
    if (tracked && can_idx) {
        const MsysGlState *st = msys_state_at(g_state_depth - 1);
        int cnt = st->draw_buffer_count;
        if (cnt > MSYS_GL_MAX_DRAW_BUFFERS) cnt = MSYS_GL_MAX_DRAW_BUFFERS;
        int covers_all_hw = (g_gl.hw_draw_buffer_count > 0 && g_gl.hw_draw_buffer_count <= cnt);
        if (st->blend_func_indexed && cnt > 1 && !covers_all_hw) {
            int changed_any = 0;
            for (int bi = 0; bi < cnt; bi++) {
                if (!had_saved &&
                    st->blend_src_rgb_i[bi] >= 0 && st->blend_dst_rgb_i[bi] >= 0 &&
                    st->blend_src_a_i[bi] >= 0 && st->blend_dst_a_i[bi] >= 0 &&
                    (GLenum)st->blend_src_rgb_i[bi] == src_rgb &&
                    (GLenum)st->blend_dst_rgb_i[bi] == dst_rgb &&
                    (GLenum)st->blend_src_a_i[bi] == src_alpha &&
                    (GLenum)st->blend_dst_a_i[bi] == dst_alpha) {
                    continue;
                }
                g_gl.BlendFuncSeparatei((GLuint)bi, src_rgb, dst_rgb, src_alpha, dst_alpha);
                g_gl_cache.calls_issued++;
                changed_any = 1;
            }
            g_gl_cache.valid_mask &= ~MSYS_GLC_BLEND_FUNC;
            g_gl_cache.idx_blend_func_valid_mask = 0u;
            if (changed_any) {
                g_gl.indexed_dirty_mask |= MSYS_GLS_BLEND_FUNC;
                msys_state_mark_dirty(MSYS_GLS_BLEND_FUNC);
            }
            return;
        }
    }
    if (!can_global) return;
    if (use_sep) {
        g_gl.BlendFuncSeparate(src_rgb, dst_rgb, src_alpha, dst_alpha);
    } else {
        g_gl.BlendFunc(src_rgb, dst_rgb);
    }
    g_gl_cache.calls_issued++;
    if (active) {
        g_gl_cache.blend_src = src_rgb;
        g_gl_cache.blend_dst = dst_rgb;
        g_gl_cache.blend_src_alpha = src_alpha;
        g_gl_cache.blend_dst_alpha = dst_alpha;
        g_gl_cache.valid_mask |= MSYS_GLC_BLEND_FUNC;
    } else {
        msys_host_shadow_invalidate_bits(MSYS_HGL_VALID_CAPS);
    }
    g_gl_cache.idx_blend_func_valid_mask = 0u;
    g_gl.indexed_dirty_mask &= ~MSYS_GLS_BLEND_FUNC;
    msys_state_mark_dirty(MSYS_GLS_BLEND_FUNC);
}

static void msys_cache_blend_func(GLenum src, GLenum dst) {
    msys_cache_blend_func_separate(src, dst, src, dst, 1);
}

static int msys_rasterizer_discard_begin(void) {
    if (!g_gl.ready || !g_gl.IsEnabled || !g_gl.Disable) return 0;
    if (g_state_depth > 0 && g_state_overflow == 0) {
        msys_cache_set_cap(GL_RASTERIZER_DISCARD, GL_FALSE);
        return 0;
    }
    if (g_gl.IsEnabled(GL_RASTERIZER_DISCARD)) {
        g_gl.Disable(GL_RASTERIZER_DISCARD);
        g_gl_cache.calls_issued++;
        return 1;
    }
    return 0;
}

static void msys_rasterizer_discard_end(int restore) {
    if (!restore) return;
    if (g_gl.Enable) {
        g_gl.Enable(GL_RASTERIZER_DISCARD);
        g_gl_cache.calls_issued++;
    } else {
        g_gl_cache.valid_mask &= ~MSYS_GLC_RASTERIZER_DISCARD;
    }
}

static void msys_state_apply_baseline_if_pending(void) {
    if (g_state_depth <= 0 || g_state_overflow > 0 || !g_gl.ready) return;
    MsysGlState *st = msys_state_at(g_state_depth - 1);
    if (st->baseline_pending == 0u) return;
    st->baseline_pending = 0u;
    /* Apply clean post-processing baseline only to slots not already touched
     * by the caller since msys_gl_save_state(). */
    if ((st->saved_mask & MSYS_GLS_SCISSOR_TEST) == 0u) {
        msys_cache_set_cap(GL_SCISSOR_TEST, GL_FALSE);
    }
    if ((st->saved_mask & MSYS_GLS_RASTERIZER_DISCARD) == 0ull &&
        g_gl.IsEnabled && g_gl.Disable) {
        msys_cache_set_cap(GL_RASTERIZER_DISCARD, GL_FALSE);
    }
    if ((st->saved_mask & MSYS_GLS_DEPTH_TEST) == 0u) {
        msys_cache_set_cap(GL_DEPTH_TEST, GL_FALSE);
    }
    if ((st->saved_mask & MSYS_GLS_STENCIL_TEST) == 0ull &&
        g_gl.IsEnabled && g_gl.Disable) {
        msys_cache_set_cap(GL_STENCIL_TEST, GL_FALSE);
    }
    if ((st->saved_mask & MSYS_GLS_CULL_FACE) == 0u) {
        msys_cache_set_cap(GL_CULL_FACE, GL_FALSE);
    }
    if ((st->saved_mask & MSYS_GLS_BLEND) == 0u) {
        msys_cache_set_cap(GL_BLEND, GL_FALSE);
    }
    if ((st->saved_mask & MSYS_GLS_SRGB) == 0u) {
        msys_cache_set_cap(GL_FRAMEBUFFER_SRGB, GL_FALSE);
    }
    if ((st->saved_mask & MSYS_GLS_DEPTH_MASK) == 0u) {
        msys_cache_depth_mask(GL_FALSE);
    }
    if ((st->saved_mask & MSYS_GLS_DEPTH_FUNC) == 0u) {
        msys_cache_depth_func(GL_LEQUAL);
    }
    if ((st->saved_mask & MSYS_GLS_COLOR_MASK) == 0u) {
        msys_cache_color_mask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
    }
    if (g_gl.alpha_test_supported > 0 && (st->saved_mask & MSYS_GLS_ALPHA_TEST) == 0ull) {
        msys_state_save_slot(MSYS_GLS_ALPHA_TEST);
        if (st->alpha_test_checked && st->alpha_test && g_gl.Disable) {
            g_gl.Disable(GL_ALPHA_TEST);
            g_gl_cache.calls_issued++;
            if (msys_cache_active()) {
                g_gl_cache.alpha_test = GL_FALSE;
                g_gl_cache.valid_mask |= MSYS_GLC_ALPHA_TEST;
            }
            msys_state_mark_dirty(MSYS_GLS_ALPHA_TEST);
        }
    }
}

static size_t msys_clamp_inst_count(size_t data_len, size_t req_count, size_t stride, size_t *bytes_out) {
    if (!bytes_out || stride == 0u || req_count == 0u || data_len < stride) return 0u;
    size_t max_by_buf = data_len / stride;
    size_t max_by_sptr = (size_t)PTRDIFF_MAX / stride;
    size_t max_n = max_by_buf < max_by_sptr ? max_by_buf : max_by_sptr;
    if (max_n > (size_t)INT32_MAX) max_n = (size_t)INT32_MAX;
    size_t n = req_count < max_n ? req_count : max_n;
    if (n == 0u) return 0u;
    *bytes_out = n * stride;
    return n;
}

static uint64_t msys_tex_bytes_per_pixel(GLenum fmt, GLenum ty) {
    uint64_t comps = 0u;
    switch (fmt) {
        case GL_RED:
        case GL_DEPTH_COMPONENT:
            comps = 1u;
            break;
        case GL_RG:
            comps = 2u;
            break;
        case GL_RGB:
        case GL_BGR:
            comps = 3u;
            break;
        case GL_RGBA:
        case GL_BGRA:
            comps = 4u;
            break;
        default:
            return 0u;
    }
    switch (ty) {
        case GL_BYTE:
        case GL_UNSIGNED_BYTE:
            return comps;
        case GL_SHORT:
        case GL_UNSIGNED_SHORT:
        case GL_HALF_FLOAT:
            return comps * 2u;
        case GL_INT:
        case GL_UNSIGNED_INT:
        case GL_FLOAT:
            return comps * 4u;
        default:
            return 0u;
    }
}

static void msys_null_term_log(uint8_t *err, size_t err_len, GLsizei written) {
    if (!err || err_len == 0u) return;
    if (written >= 0 && (size_t)written < err_len) {
        err[(size_t)written] = 0u;
    } else {
        err[err_len - 1u] = 0u;
    }
}

static int msys_ptr_valid(const void *p) {
    intptr_t v = (intptr_t)p;
    return v != 0 && v != 1 && v != 2 && v != 3 && v != -1;
}

static void msys_copy_cstr(char *dst, size_t dst_cap, const uint8_t *src, size_t src_len) {
    if (!dst || dst_cap == 0) return;
    size_t n = 0;
    if (src && src_len > 0) {
        n = src_len < (dst_cap - 1) ? src_len : (dst_cap - 1);
        for (size_t i = 0; i < n; i++) {
            if (src[i] == 0) {
                n = i;
                break;
            }
            dst[i] = (char)src[i];
        }
    }
    dst[n] = '\0';
}

static int32_t msys_write_slice(uint8_t *out, size_t out_len, const char *src, size_t src_len) {
    if (out && out_len > 0 && src && src_len > 0) {
        size_t n = src_len < out_len ? src_len : out_len;
        memcpy(out, src, n);
    }
    return src_len > (size_t)INT32_MAX ? INT32_MAX : (int32_t)src_len;
}

static void msys_drain_errors_with(GLenum (MSYS_GLAPI *get_err)(void)) {
    if (!get_err) return;
    for (int i = 0; i < 16; i++) {
        if (get_err() == GL_NO_ERROR) break;
    }
}

static void msys_drain_errors(void) {
    msys_drain_errors_with(g_gl.GetError);
}

static GLenum msys_gl_take_error(void) {
    if (!g_gl.GetError) return GL_NO_ERROR;
    GLenum first = GL_NO_ERROR;
    for (int i = 0; i < 16; i++) {
        GLenum err = g_gl.GetError();
        if (err == GL_NO_ERROR) break;
        if (first == GL_NO_ERROR) first = err;
    }
    return first;
}

static uint32_t msys_next_ctx_gen(uint32_t cur) {
    uint32_t next = cur + 1u;
    return next == 0u ? 1u : next;
}

static uint32_t msys_next_ring_gen(uint32_t cur) {
    uint32_t next = (cur + 1u) & 0x00FFFFFFu;
    return next == 0u ? 1u : next;
}

static uint64_t msys_next_stream_gen(uint64_t cur) {
    uint64_t next = cur + 1u;
    return next == 0u ? 1u : next;
}

static void msys_pbo_ring_retire_in_flight(MsysPboReadRing *r, int delete_fences) {
    if (!r) return;
    for (int i = 0; i < 2; i++) {
        if (r->fence[i] != 0u) {
            if (delete_fences) msys_gl_fence_delete(r->fence[i]);
            r->fence[i] = 0u;
        }
        r->in_flight[i] = 0;
        r->pending_fbo[i] = 0u;
        r->pending_x[i] = 0;
        r->pending_y[i] = 0;
        r->pending_w[i] = 0;
        r->pending_h[i] = 0;
        r->pending_bytes[i] = 0u;
        r->pending_gen[i] = 0u;
    }
    r->read_idx = 0;
    r->write_idx = 0;
    r->stream_gen = msys_next_stream_gen(r->stream_gen);
}

static void msys_pbo_ring_clear(MsysPboReadRing *r, int delete_gl_objects) {
    if (!r) return;
    uint32_t keep_gen = r->ring_gen;
    if (delete_gl_objects) {
        msys_pbo_ring_retire_in_flight(r, 1);
        if (g_gl.DeleteBuffers) {
            for (int i = 0; i < 2; i++) {
                if (r->pbo[i] != 0u) {
                    GLuint buf = r->pbo[i];
                    g_gl.DeleteBuffers(1, &buf);
                }
            }
        }
    }
    memset(r, 0, sizeof(*r));
    r->ring_gen = keep_gen;
}

static void msys_pbo_clear_all_tables(int delete_gl_objects) {
    for (uint32_t i = 0u; i < MSYS_GL_DEFAULT_PBO_RINGS; i++) {
        msys_pbo_ring_clear(&g_default_pbo_rings[i], delete_gl_objects);
    }
    for (uint32_t i = 0u; i < MSYS_GL_POOL_PBO_RINGS; i++) {
        if (g_pool_pbo_rings[i].in_use) {
            g_pool_pbo_rings[i].ring_gen = msys_next_ring_gen(g_pool_pbo_rings[i].ring_gen);
        }
        msys_pbo_ring_clear(&g_pool_pbo_rings[i], delete_gl_objects);
    }
}

/* Explicitly deletes all GL objects owned by this shim (PBO readback rings,
 * pending sync fences, lazy empty VAO, and timer queries) on the owning GL
 * context, then clears all dispatch and cache state. Call before destroying
 * or replacing the active GL context. Never call on a different context. */
void msys_gl_shutdown(void) {
    if (g_gl.ready) {
        msys_pbo_clear_all_tables(1);
        if (g_gl.empty_vao != 0u && g_gl.DeleteVertexArrays) {
            GLuint vao = g_gl.empty_vao;
            g_gl.DeleteVertexArrays(1, &vao);
        }
        if (g_gl.timer_active && g_gl.EndQuery) {
            g_gl.EndQuery(GL_TIME_ELAPSED);
        }
        if (g_gl.DeleteQueries) {
            for (int i = 0; i < 2; i++) {
                if (g_gl.timer_q[i] != 0u) {
                    GLuint q = g_gl.timer_q[i];
                    g_gl.DeleteQueries(1, &q);
                }
            }
        }
    } else {
        msys_pbo_clear_all_tables(0);
    }
    memset(&g_gl, 0, sizeof(g_gl));
    g_gl_ctx_gen = msys_next_ctx_gen(g_gl_ctx_gen);
    msys_stream_buf_clear();
    msys_owned_vao_clear_all();
    g_host_gl_shadow = NULL;
    g_state_depth = 0;
    g_state_overflow = 0;
    msys_state_free_extra();
    {
        int32_t keep_enabled = g_gl_cache.enabled;
        memset(&g_gl_cache, 0, sizeof(g_gl_cache));
        g_gl_cache.enabled = keep_enabled;
    }
}

static void *msys_resolve_proc(
    const char *name,
    msys_loader_fn user_loader,
    msys_loader_fn glfw_loader,
    void *gl_mod
) {
    void *p = NULL;
    if (user_loader) {
        p = user_loader(name);
        if (msys_ptr_valid(p)) return p;
    }
    if (glfw_loader) {
        p = glfw_loader(name);
        if (msys_ptr_valid(p)) return p;
    }
#ifdef _WIN32
    HMODULE hm = (HMODULE)gl_mod;
    if (hm) {
        msys_wgl_gpa_fn wgl_gpa = (msys_wgl_gpa_fn)(void *)GetProcAddress(hm, "wglGetProcAddress");
        if (wgl_gpa) {
            p = (void *)wgl_gpa(name);
            if (msys_ptr_valid(p)) return p;
        }
        p = (void *)GetProcAddress(hm, name);
        if (msys_ptr_valid(p)) return p;
    }
#elif defined(__APPLE__)
    (void)gl_mod;
    p = dlsym(RTLD_DEFAULT, name);
    if (msys_ptr_valid(p)) return p;
#else
    const MsysLinuxGlLoader *ll = (const MsysLinuxGlLoader *)gl_mod;
    if (ll && ll->glx_gpa) {
        p = ll->glx_gpa((const unsigned char *)name);
        if (msys_ptr_valid(p)) return p;
    }
    if (ll && ll->egl_gpa) {
        p = ll->egl_gpa(name);
        if (msys_ptr_valid(p)) return p;
    }
    p = dlsym(RTLD_DEFAULT, name);
    if (msys_ptr_valid(p)) return p;
#endif
    return NULL;
}

static int msys_gl_parse_version(const char *ver, int *major_out, int *minor_out) {
    if (major_out) *major_out = 0;
    if (minor_out) *minor_out = 0;
    if (!ver || ver[0] < '0' || ver[0] > '9') return 0;
    int maj = 0;
    const char *p = ver;
    while (*p >= '0' && *p <= '9') {
        if (maj > 1000) return 0;
        maj = maj * 10 + (int)(*p - '0');
        p++;
    }
    if (*p != '.') return 0;
    p++;
    if (*p < '0' || *p > '9') return 0;
    int minv = 0;
    while (*p >= '0' && *p <= '9') {
        if (minv > 1000) return 0;
        minv = minv * 10 + (int)(*p - '0');
        p++;
    }
    if (*p != '\0' && *p != '.' && *p != ' ') return 0;
    if (major_out) *major_out = maj;
    if (minor_out) *minor_out = minv;
    return 1;
}

static int msys_gl_has_extension(const MsysGlProcs *gl, const char *ext_name) {
    if (!gl || !ext_name || ext_name[0] == '\0') return 0;
    size_t nlen = strlen(ext_name);
    if (gl->gl_major >= 3 && gl->GetStringi && gl->GetIntegerv) {
        GLint num_ext = 0;
        gl->GetIntegerv(GL_NUM_EXTENSIONS, &num_ext);
        GLenum err = gl->GetError ? gl->GetError() : GL_NO_ERROR;
        msys_drain_errors_with(gl->GetError);
        if (err == GL_NO_ERROR && num_ext > 0) {
            for (GLint i = 0; i < num_ext; i++) {
                const char *e = (const char *)gl->GetStringi(GL_EXTENSIONS, (GLuint)i);
                if (e && strcmp(e, ext_name) == 0) {
                    msys_drain_errors_with(gl->GetError);
                    return 1;
                }
            }
            msys_drain_errors_with(gl->GetError);
            return 0;
        }
        if (gl->is_core_profile) {
            return 0;
        }
    }
    if (!gl->is_core_profile && gl->GetString) {
        const char *exts = (const char *)gl->GetString(GL_EXTENSIONS);
        msys_drain_errors_with(gl->GetError);
        if (!exts) return 0;
        const char *p = exts;
        while (*p != '\0') {
            while (*p == ' ') p++;
            const char *start = p;
            while (*p != '\0' && *p != ' ') p++;
            if ((size_t)(p - start) == nlen && memcmp(start, ext_name, nlen) == 0) {
                return 1;
            }
        }
    }
    return 0;
}

#define LOAD_GL(field) do { \
    void *sym_ptr = msys_resolve_proc("gl" #field, user_loader, glfw_loader, gl_mod); \
    memcpy(&next.field, &sym_ptr, sizeof(next.field)); \
} while (0)

int32_t msys_gl_init(uint64_t loader_fn) {
    MsysGlProcs next;
    memset(&next, 0, sizeof(next));

    msys_loader_fn user_loader = NULL;
    if (loader_fn != 0u) {
        if ((uint64_t)(uintptr_t)loader_fn != loader_fn) return -1;
        uintptr_t addr = (uintptr_t)loader_fn;
        memcpy(&user_loader, &addr, sizeof(user_loader));
    }
    msys_loader_fn glfw_loader = NULL;
    void *gl_mod = NULL;

#ifdef _WIN32
    HMODULE ogl = GetModuleHandleA("opengl32.dll");
    if (!ogl) ogl = LoadLibraryA("opengl32.dll");
    gl_mod = (void *)ogl;
    if (!user_loader) {
        HMODULE glfw = GetModuleHandleA("glfw.dll");
        if (!glfw) glfw = GetModuleHandleA("glfw3.dll");
        if (glfw) {
            void *sym = (void *)GetProcAddress(glfw, "glfwGetProcAddress");
            if (sym) memcpy(&glfw_loader, &sym, sizeof(glfw_loader));
        }
        if (ogl) {
            msys_wgl_cur_fn wgl_cur = (msys_wgl_cur_fn)(void *)GetProcAddress(ogl, "wglGetCurrentContext");
            if (wgl_cur && wgl_cur() == NULL) {
                return -1;
            }
        } else {
            return -1;
        }
    }
#elif defined(__APPLE__)
    if (!user_loader) {
        msys_cgl_cur_fn cgl_cur = NULL;
        void *sym = dlsym(RTLD_DEFAULT, "CGLGetCurrentContext");
        if (sym) memcpy(&cgl_cur, &sym, sizeof(cgl_cur));
        if (cgl_cur && cgl_cur() == NULL) {
            return -1;
        }
    }
#else
    MsysLinuxGlLoader linux_loader;
    memset(&linux_loader, 0, sizeof(linux_loader));
    void *egl_mod = NULL;
    {
        void *sym = dlsym(RTLD_DEFAULT, "glXGetProcAddressARB");
        if (sym) memcpy(&linux_loader.glx_gpa, &sym, sizeof(linux_loader.glx_gpa));
    }
    if (!user_loader) {
        msys_glx_cur_fn glx_cur = NULL;
        void *glx_sym = dlsym(RTLD_DEFAULT, "glXGetCurrentContext");
        if (glx_sym) memcpy(&glx_cur, &glx_sym, sizeof(glx_cur));

        int has_ctx = (glx_cur && glx_cur() != NULL) ? 1 : 0;
        msys_egl_cur_fn egl_cur = NULL;
        if (!has_ctx) {
            void *egl_sym = msys_linux_egl_sym("eglGetCurrentContext", &egl_mod);
            if (egl_sym) memcpy(&egl_cur, &egl_sym, sizeof(egl_cur));
            if (egl_cur && egl_cur() != NULL) {
                has_ctx = 1;
                void *egl_gpa_sym = msys_linux_egl_sym("eglGetProcAddress", &egl_mod);
                if (egl_gpa_sym) {
                    memcpy(&linux_loader.egl_gpa, &egl_gpa_sym, sizeof(linux_loader.egl_gpa));
                }
            }
        }
        if ((glx_cur || egl_cur) && !has_ctx) {
            if (egl_mod) {
                dlclose(egl_mod);
                egl_mod = NULL;
            }
            return -1;
        }
    }
    gl_mod = (void *)&linux_loader;
#endif

    LOAD_GL(GetString);
    LOAD_GL(GetStringi);
    LOAD_GL(GetError);
    LOAD_GL(GetIntegerv);
    LOAD_GL(GetBooleanv);
    LOAD_GL(GetFloatv);
    LOAD_GL(GetDoublev);
    LOAD_GL(GetIntegeri_v);
    LOAD_GL(GetFloati_v);
    LOAD_GL(GetInteger64i_v);
    LOAD_GL(GetBooleani_v);
    LOAD_GL(IsEnabled);
    LOAD_GL(IsEnabledi);
    LOAD_GL(Enable);
    LOAD_GL(Disable);
    LOAD_GL(Enablei);
    LOAD_GL(Disablei);
    LOAD_GL(Viewport);
    LOAD_GL(ViewportIndexedf);
    LOAD_GL(Scissor);
    LOAD_GL(BlendFunc);
    LOAD_GL(BlendFuncSeparate);
    LOAD_GL(BlendFuncSeparatei);
    LOAD_GL(BlendEquation);
    LOAD_GL(BlendEquationSeparate);
    LOAD_GL(BlendEquationi);
    LOAD_GL(BlendEquationSeparatei);
    LOAD_GL(DepthMask);
    LOAD_GL(DepthFunc);
    LOAD_GL(ColorMask);
    LOAD_GL(ColorMaski);
    LOAD_GL(ClearColor);
    LOAD_GL(ClearDepth);
    LOAD_GL(Clear);
    LOAD_GL(PixelStorei);
    LOAD_GL(ReadBuffer);
    LOAD_GL(ReadPixels);
    LOAD_GL(Flush);

    LOAD_GL(ActiveTexture);
    LOAD_GL(GenTextures);
    LOAD_GL(DeleteTextures);
    LOAD_GL(BindTexture);
    LOAD_GL(TexParameteri);
    LOAD_GL(TexParameterfv);
    LOAD_GL(GetTexLevelParameteriv);
    LOAD_GL(TexImage2D);
    LOAD_GL(TexSubImage2D);
    LOAD_GL(TexImage3D);
    LOAD_GL(TexSubImage3D);
    LOAD_GL(CopyTexSubImage3D);
    LOAD_GL(GenerateMipmap);
    LOAD_GL(GenerateTextureMipmap);
    LOAD_GL(GenSamplers);
    LOAD_GL(DeleteSamplers);
    LOAD_GL(SamplerParameteri);
    LOAD_GL(BindSampler);

    LOAD_GL(CreateShader);
    LOAD_GL(DeleteShader);
    LOAD_GL(ShaderSource);
    LOAD_GL(CompileShader);
    LOAD_GL(GetShaderiv);
    LOAD_GL(GetShaderInfoLog);
    LOAD_GL(CreateProgram);
    LOAD_GL(DeleteProgram);
    LOAD_GL(AttachShader);
    LOAD_GL(DetachShader);
    LOAD_GL(LinkProgram);
    LOAD_GL(UseProgram);
    LOAD_GL(GetProgramiv);
    LOAD_GL(GetProgramInfoLog);
    LOAD_GL(ProgramParameteri);
    LOAD_GL(GetProgramBinary);
    LOAD_GL(ProgramBinary);
    LOAD_GL(GetUniformLocation);
    LOAD_GL(Uniform1i);
    LOAD_GL(Uniform1iv);
    LOAD_GL(Uniform2iv);
    LOAD_GL(Uniform1fv);
    LOAD_GL(Uniform2fv);
    LOAD_GL(Uniform3fv);
    LOAD_GL(Uniform4f);
    LOAD_GL(Uniform4fv);
    LOAD_GL(UniformMatrix4fv);
    LOAD_GL(ProgramUniform1i);
    LOAD_GL(ProgramUniform4f);
    LOAD_GL(ProgramUniformMatrix4fv);
    LOAD_GL(GetUniformBlockIndex);
    LOAD_GL(UniformBlockBinding);

    LOAD_GL(GenBuffers);
    LOAD_GL(DeleteBuffers);
    LOAD_GL(BindBuffer);
    LOAD_GL(BufferData);
    LOAD_GL(BufferSubData);
    LOAD_GL(GetBufferParameteriv);
    LOAD_GL(GetBufferParameteri64v);
    LOAD_GL(BindBufferBase);
    LOAD_GL(BindBufferRange);
    LOAD_GL(BufferStorage);
    LOAD_GL(MapBufferRange);
    LOAD_GL(FlushMappedBufferRange);
    LOAD_GL(UnmapBuffer);
    LOAD_GL(CopyBufferSubData);

    LOAD_GL(GenFramebuffers);
    LOAD_GL(DeleteFramebuffers);
    LOAD_GL(BindFramebuffer);
    LOAD_GL(FramebufferTexture2D);
    LOAD_GL(FramebufferRenderbuffer);
    LOAD_GL(GenRenderbuffers);
    LOAD_GL(DeleteRenderbuffers);
    LOAD_GL(BindRenderbuffer);
    LOAD_GL(RenderbufferStorage);
    LOAD_GL(CheckFramebufferStatus);
    LOAD_GL(DrawBuffers);
    LOAD_GL(BlitFramebuffer);

    LOAD_GL(GenVertexArrays);
    LOAD_GL(DeleteVertexArrays);
    LOAD_GL(BindVertexArray);
    LOAD_GL(IsVertexArray);
    LOAD_GL(EnableVertexAttribArray);
    LOAD_GL(DisableVertexAttribArray);
    LOAD_GL(VertexAttribPointer);
    LOAD_GL(VertexAttribIPointer);
    LOAD_GL(VertexAttribDivisor);
    LOAD_GL(DrawArrays);
    LOAD_GL(DrawArraysInstanced);
    LOAD_GL(DrawArraysInstancedBaseInstance);
    LOAD_GL(DrawElementsInstanced);
    LOAD_GL(MultiDrawArrays);
    LOAD_GL(DrawElementsBaseVertex);
    LOAD_GL(MultiDrawElementsBaseVertex);
    LOAD_GL(MultiDrawArraysIndirect);
    LOAD_GL(DrawElementsIndirect);
    LOAD_GL(MultiDrawElementsIndirect);

    LOAD_GL(GenQueries);
    LOAD_GL(DeleteQueries);
    LOAD_GL(BeginQuery);
    LOAD_GL(EndQuery);
    LOAD_GL(GetQueryObjectuiv);
    LOAD_GL(GetQueryObjectui64v);

    LOAD_GL(FenceSync);
    LOAD_GL(ClientWaitSync);
    LOAD_GL(DeleteSync);

    void (MSYS_GLAPI *blend_func_sep_i_arb)(GLuint, GLenum, GLenum, GLenum, GLenum) = NULL;
    void (MSYS_GLAPI *blend_eq_i_arb)(GLuint, GLenum) = NULL;
    void (MSYS_GLAPI *blend_eq_sep_i_arb)(GLuint, GLenum, GLenum) = NULL;
    {
        void *sym_fsi = msys_resolve_proc("glBlendFuncSeparateiARB", user_loader, glfw_loader, gl_mod);
        void *sym_i = msys_resolve_proc("glBlendEquationiARB", user_loader, glfw_loader, gl_mod);
        void *sym_si = msys_resolve_proc("glBlendEquationSeparateiARB", user_loader, glfw_loader, gl_mod);
        memcpy(&blend_func_sep_i_arb, &sym_fsi, sizeof(blend_func_sep_i_arb));
        memcpy(&blend_eq_i_arb, &sym_i, sizeof(blend_eq_i_arb));
        memcpy(&blend_eq_sep_i_arb, &sym_si, sizeof(blend_eq_sep_i_arb));
    }
#if !defined(_WIN32) && !defined(__APPLE__)
    if (egl_mod) {
        dlclose(egl_mod);
        egl_mod = NULL;
    }
#endif

    if (!next.GetString || !next.GetIntegerv || !next.CreateProgram ||
        !next.CreateShader || !next.UseProgram || !next.GenBuffers ||
        !next.GenFramebuffers || !next.GenVertexArrays || !next.DrawArrays) {
        return -2;
    }

    const char *ver_str = (const char *)next.GetString(GL_VERSION);
    if (ver_str == NULL) {
        return -1;
    }

    msys_drain_errors_with(next.GetError);
    GLint ver_major = 0, ver_minor = -1, profile_mask = 0;
    int parsed_major = 0, parsed_minor = 0;
    int has_parsed_ver = msys_gl_parse_version(ver_str, &parsed_major, &parsed_minor);
    next.GetIntegerv(GL_MAJOR_VERSION, &ver_major);
    if (next.GetError) {
        if (next.GetError() != GL_NO_ERROR) ver_major = 0;
        msys_drain_errors_with(next.GetError);
    }
    if (ver_major >= 3) {
        next.GetIntegerv(GL_MINOR_VERSION, &ver_minor);
        if (next.GetError) {
            if (next.GetError() != GL_NO_ERROR) ver_minor = -1;
            msys_drain_errors_with(next.GetError);
        }
    } else if (ver_major <= 0 && has_parsed_ver) {
        ver_major = (GLint)parsed_major;
    }
    if (ver_major >= 3) {
        next.GetIntegerv(GL_CONTEXT_PROFILE_MASK, &profile_mask);
    }
    if (ver_minor < 0) {
        ver_minor = (has_parsed_ver && (GLint)parsed_major == ver_major) ? (GLint)parsed_minor : 0;
    }
    next.gl_major = ver_major > 0 ? (int)ver_major : 0;
    next.gl_minor = ver_minor > 0 ? (int)ver_minor : 0;
    next.is_core_profile = (ver_major >= 3) && ((profile_mask & GL_CONTEXT_CORE_PROFILE_BIT) != 0);
    msys_drain_errors_with(next.GetError);
    if (!next.is_core_profile && next.IsEnabled && next.GetError) {
        (void)next.IsEnabled(GL_ALPHA_TEST);
        if (next.GetError() == GL_NO_ERROR) {
            next.alpha_test_supported = 1;
        } else {
            next.alpha_test_supported = -1;
            next.is_core_profile = 1;
            msys_drain_errors_with(next.GetError);
        }
    } else {
        next.alpha_test_supported = -1;
    }

    {
        // Gate indexed blend factors and equations on desktop GL 4.0+ or GL_ARB_draw_buffers_blend
        // so non-null GLX dispatch stubs on older contexts fall back to the global path.
        int is_gles = (strncmp(ver_str, "OpenGL ES", 9u) == 0) ? 1 : 0;
        next.is_gles = is_gles;
        int has_core_40 = (!is_gles && next.gl_major >= 4) ? 1 : 0;
        int has_arb_dbb = msys_gl_has_extension(&next, "GL_ARB_draw_buffers_blend");
        if (has_core_40) {
            if (!next.BlendFuncSeparatei && has_arb_dbb) {
                next.BlendFuncSeparatei = blend_func_sep_i_arb;
            }
            if (!next.BlendEquationSeparatei && has_arb_dbb) {
                next.BlendEquationSeparatei = blend_eq_sep_i_arb;
            }
            if (!next.BlendEquationi && has_arb_dbb) {
                next.BlendEquationi = blend_eq_i_arb;
            }
            next.indexed_blend_func_supported =
                (next.GetIntegeri_v != NULL && next.BlendFuncSeparatei != NULL) ? 1 : 0;
            next.indexed_blend_eq_supported =
                (next.GetIntegeri_v != NULL &&
                 (next.BlendEquationSeparatei != NULL || next.BlendEquationi != NULL)) ? 1 : 0;
        } else if (has_arb_dbb) {
            // Prefer ARB entry points below GL 4.0; never trust un-suffixed core 4.0 stubs.
            next.BlendFuncSeparatei = blend_func_sep_i_arb;
            next.BlendEquationSeparatei = blend_eq_sep_i_arb;
            next.BlendEquationi = blend_eq_i_arb;
            next.indexed_blend_func_supported =
                (next.GetIntegeri_v != NULL && next.BlendFuncSeparatei != NULL) ? 1 : 0;
            next.indexed_blend_eq_supported =
                (next.GetIntegeri_v != NULL &&
                 (next.BlendEquationSeparatei != NULL || next.BlendEquationi != NULL)) ? 1 : 0;
        } else {
            next.BlendFuncSeparatei = NULL;
            next.BlendEquationSeparatei = NULL;
            next.BlendEquationi = NULL;
            next.indexed_blend_func_supported = 0;
            next.indexed_blend_eq_supported = 0;
        }

        // Gate indexed GL_SCISSOR_TEST on desktop GL 4.1+ or GL_ARB_viewport_array
        // (GL 3.0+ core provides glIsEnabledi/glEnablei/glDisablei, but GL_SCISSOR_TEST
        // is only a valid indexed target with viewport arrays; keep the entry points
        // intact because GL_BLEND still uses them on GL 3.0+).
        int has_core_41 = (!is_gles && (next.gl_major > 4 || (next.gl_major == 4 && next.gl_minor >= 1))) ? 1 : 0;
        int has_arb_vpa = (!is_gles && !has_core_41 && next.gl_major >= 3)
            ? msys_gl_has_extension(&next, "GL_ARB_viewport_array") : 0;
        next.indexed_scissor_supported =
            ((has_core_41 || has_arb_vpa) &&
             next.IsEnabledi != NULL &&
             next.Enablei != NULL &&
             next.Disablei != NULL) ? 1 : 0;
        next.indexed_viewport_supported =
            ((has_core_41 || has_arb_vpa) &&
             next.GetFloati_v != NULL &&
             next.ViewportIndexedf != NULL) ? 1 : 0;

        // Gate glColorMaski / glGetBooleani_v on desktop GL 3.0+ so non-null stubs
        // on older contexts fall back to the global color-mask path.
        next.indexed_color_mask_supported =
            (!is_gles && next.gl_major >= 3 &&
             next.GetBooleani_v != NULL &&
             next.ColorMaski != NULL) ? 1 : 0;
    }

    GLint max_units = 16;
    next.GetIntegerv(GL_MAX_COMBINED_TEXTURE_IMAGE_UNITS, &max_units);
    if (max_units <= 0) max_units = 13;
    next.hw_tex_unit_count = (int)max_units;
    if (max_units > MSYS_GL_TEX_UNITS) max_units = MSYS_GL_TEX_UNITS;
    next.tex_unit_count = (int)max_units;

    GLint max_db = 1;
    next.GetIntegerv(GL_MAX_DRAW_BUFFERS, &max_db);
    if (max_db <= 0) max_db = 1;
    next.hw_draw_buffer_count = (int)max_db;
    if (max_db > MSYS_GL_MAX_DRAW_BUFFERS) max_db = MSYS_GL_MAX_DRAW_BUFFERS;
    next.draw_buffer_count = (int)max_db;
    msys_drain_errors_with(next.GetError);

    GLint nbf = 0;
    if (next.GetProgramBinary && next.ProgramBinary) {
        next.GetIntegerv(GL_NUM_PROGRAM_BINARY_FORMATS, &nbf);
        msys_drain_errors_with(next.GetError);
    }
    next.num_binary_formats = nbf > 0 ? (int)nbf : 0;
    next.ready = 1;

    /* Commit only after the new context validates. Do not issue glDelete* on
     * prior object names here because the previous context may already be lost
     * or distinct; callers must invoke msys_gl_shutdown() on the owning context
     * before replacing it. */
    msys_pbo_clear_all_tables(0);
    g_gl_ctx_gen = msys_next_ctx_gen(g_gl_ctx_gen);
    msys_stream_buf_clear();
    msys_owned_vao_clear_all();
    g_state_depth = 0;
    g_state_overflow = 0;
    msys_state_free_extra();
    {
        int32_t keep_enabled = g_gl_cache.enabled;
        memset(&g_gl_cache, 0, sizeof(g_gl_cache));
        g_gl_cache.enabled = keep_enabled;
        g_gl_cache.valid_mask = MSYS_GLC_DRAW_INDIRECT_BUF;
        g_gl_cache.tex2d_valid_mask = 0xFFFFF000u;
        g_gl_cache.tex2d_array_valid_mask = 0xFFFFF000u;
        g_gl_cache.sampler_valid_mask = 0xFFFFF000u;
        g_gl_cache.ubo_valid_mask = 0xFFC0u;
    }
    g_gl = next;
    return 0;
}

#undef LOAD_GL

static void msys_save_state_impl(uint8_t minimal) {
    if (!g_gl.ready) return;
    if (g_state_overflow > 0 || g_state_depth >= MSYS_GL_STATE_MAX_DEPTH) {
        if (g_state_overflow < INT32_MAX) g_state_overflow++;
        return;
    }
    if (g_state_depth >= MSYS_GL_STATE_STACK) {
        int need = g_state_depth - MSYS_GL_STATE_STACK + 1;
        if (need > g_state_extra_cap) {
            int new_cap = g_state_extra_cap > 0 ? g_state_extra_cap * 2 : 4;
            int max_extra = MSYS_GL_STATE_MAX_DEPTH - MSYS_GL_STATE_STACK;
            if (new_cap < need) new_cap = need;
            if (new_cap > max_extra) new_cap = max_extra;
            MsysGlState *grown = (MsysGlState *)realloc(
                g_state_extra, (size_t)new_cap * sizeof(MsysGlState)
            );
            if (!grown) {
                g_state_overflow++;
                return;
            }
            g_state_extra = grown;
            g_state_extra_cap = new_cap;
        }
    }
    if (g_state_depth == 0) {
        /* Entering from external GL (Minecraft): keep Marrow-exclusive high slots
         * and seed host-shared slots from g_host_gl_shadow when published. */
        msys_cache_enter_from_host();
    }
    MsysGlState *st = msys_state_at(g_state_depth++);
    memset(st, 0, sizeof(*st));
    st->prev_indexed_dirty_mask = g_gl.indexed_dirty_mask;
    st->is_minimal = minimal;
    st->baseline_pending = minimal == 0u ? 1u : 0u;
    st->active_texture = (GLint)GL_TEXTURE0;
    st->blend_src_rgb = (GLint)GL_ONE;
    st->blend_dst_rgb = (GLint)GL_ZERO;
    st->blend_src_a = (GLint)GL_ONE;
    st->blend_dst_a = (GLint)GL_ZERO;
    st->blend_eq_rgb = (GLint)GL_FUNC_ADD;
    st->blend_eq_a = (GLint)GL_FUNC_ADD;
    st->depth_mask = GL_TRUE;
    st->color_mask[0] = GL_TRUE;
    st->color_mask[1] = GL_TRUE;
    st->color_mask[2] = GL_TRUE;
    st->color_mask[3] = GL_TRUE;
    g_gl_cache.dirty_mask = 0u;
    g_gl_cache.tex2d_dirty_mask = 0u;
    g_gl_cache.tex2d_array_dirty_mask = 0u;
}

void msys_gl_save_state(void) {
    msys_save_state_impl(0u);
}

void msys_gl_save_state_minimal(void) {
    msys_save_state_impl(1u);
}

static void msys_restore_active_unit(uint32_t unit, int active) {
    if (!g_gl.ActiveTexture) return;
    if (active &&
        (g_gl_cache.valid_mask & MSYS_GLC_ACTIVE_UNIT) != 0u &&
        g_gl_cache.active_unit == unit) {
        g_gl_cache.calls_saved++;
        return;
    }
    g_gl.ActiveTexture(GL_TEXTURE0 + (GLenum)unit);
    g_gl_cache.calls_issued++;
    if (active) {
        g_gl_cache.active_unit = unit;
        g_gl_cache.valid_mask |= MSYS_GLC_ACTIVE_UNIT;
    }
}

static void msys_restore_buf_slot(
    GLenum target, uint64_t cbit, GLuint *cslot, GLint saved, int active
) {
    GLuint orig = msys_u32_id(saved);
    if (!active || (g_gl_cache.valid_mask & cbit) == 0ull || *cslot != orig) {
        g_gl.BindBuffer(target, orig);
        g_gl_cache.calls_issued++;
        if (active) {
            *cslot = orig;
            g_gl_cache.valid_mask |= cbit;
        }
    } else {
        g_gl_cache.calls_saved++;
    }
}

static void msys_restore_cap(GLenum cap, uint64_t cbit, GLboolean *cslot, GLboolean on, int active) {
    GLboolean norm = on ? GL_TRUE : GL_FALSE;
    if (active && (g_gl_cache.valid_mask & cbit) != 0ull && *cslot == norm) {
        g_gl_cache.calls_saved++;
        return;
    }
    if (cap == GL_SCISSOR_TEST) {
        if (!msys_scissor_set(norm)) return;
    } else if (norm) {
        if (!g_gl.Enable) return;
        g_gl.Enable(cap);
    } else {
        if (!g_gl.Disable) return;
        g_gl.Disable(cap);
    }
    g_gl_cache.calls_issued++;
    if (active) {
        *cslot = norm;
        g_gl_cache.valid_mask |= cbit;
    }
}

void msys_gl_restore_state(void) {
    if (!g_gl.ready) return;
    if (g_state_overflow > 0) {
        g_state_overflow--;
        return;
    }
    if (g_state_depth <= 0) {
        msys_gl_cache_invalidate();
        return;
    }
    const MsysGlState *st = msys_state_at(g_state_depth - 1);
    const uint64_t dirty = st->dirty_mask;
    const uint32_t tex_any = st->tex2d_dirty_mask | st->tex2d_array_dirty_mask;
    const int active = g_gl_cache.enabled != 0;

    if (dirty != 0ull || tex_any != 0u || st->sampler_dirty_mask != 0u || st->ubo_dirty_mask != 0u) {
        if (st->sampler_dirty_mask != 0u && g_gl.BindSampler) {
            for (int u = 0; u < g_gl.tex_unit_count; u++) {
                uint32_t bit = 1u << (uint32_t)u;
                if ((st->sampler_dirty_mask & bit) == 0u) continue;
                GLuint sid = msys_u32_id(st->sampler[u]);
                if (!active || (g_gl_cache.sampler_valid_mask & bit) == 0u ||
                    g_gl_cache.sampler[u] != sid) {
                    g_gl.BindSampler((GLuint)u, sid);
                    g_gl_cache.calls_issued++;
                    if (active) {
                        g_gl_cache.sampler[u] = sid;
                        g_gl_cache.sampler_valid_mask |= bit;
                    }
                } else {
                    g_gl_cache.calls_saved++;
                }
            }
        }
        if (tex_any != 0u && g_gl.ActiveTexture && g_gl.BindTexture) {
            /* Walk downward so ascending bind sequences (e.g. 0 -> 1 -> 2)
             * reuse the highest active unit first and finish closest to 0. */
            for (int u = g_gl.tex_unit_count - 1; u >= 0; u--) {
                uint32_t bit = 1u << (uint32_t)u;
                if ((tex_any & bit) == 0u) continue;
                int dirty_2d = (st->tex2d_dirty_mask & bit) != 0u;
                int dirty_arr = (st->tex2d_array_dirty_mask & bit) != 0u;
                GLuint tid = dirty_2d ? msys_u32_id(st->tex2d[u]) : 0u;
                GLuint aid = dirty_arr ? msys_u32_id(st->tex2d_array[u]) : 0u;
                int need_2d = dirty_2d && (!active ||
                    (g_gl_cache.tex2d_valid_mask & bit) == 0u ||
                    g_gl_cache.tex2d[u] != tid);
                int need_arr = dirty_arr && (!active ||
                    (g_gl_cache.tex2d_array_valid_mask & bit) == 0u ||
                    g_gl_cache.tex2d_array[u] != aid);
                if (dirty_2d && !need_2d) g_gl_cache.calls_saved++;
                if (dirty_arr && !need_arr) g_gl_cache.calls_saved++;
                if (!need_2d && !need_arr) continue;
                msys_restore_active_unit((uint32_t)u, active);
                if (need_2d) {
                    g_gl.BindTexture(GL_TEXTURE_2D, tid);
                    g_gl_cache.calls_issued++;
                    if (active) {
                        g_gl_cache.tex2d[u] = tid;
                        g_gl_cache.tex2d_valid_mask |= bit;
                    }
                }
                if (need_arr) {
                    g_gl.BindTexture(GL_TEXTURE_2D_ARRAY, aid);
                    g_gl_cache.calls_issued++;
                    if (active) {
                        g_gl_cache.tex2d_array[u] = aid;
                        g_gl_cache.tex2d_array_valid_mask |= bit;
                    }
                }
            }
        }
        if (((dirty & MSYS_GLS_ACTIVE_UNIT) != 0u || tex_any != 0u) && g_gl.ActiveTexture) {
            uint32_t orig_unit = st->active_texture >= (GLint)GL_TEXTURE0
                ? (uint32_t)(st->active_texture - (GLint)GL_TEXTURE0) : 0u;
            msys_restore_active_unit(orig_unit, active);
        }
        if (st->ubo_dirty_mask != 0u && g_gl.BindBufferBase) {
            for (GLuint idx = 0u; idx < (GLuint)MSYS_GL_UBO_SLOTS; idx++) {
                uint16_t ubit = (uint16_t)(1u << idx);
                if ((st->ubo_dirty_mask & ubit) == 0u) continue;
                GLuint ubuf = msys_u32_id(st->ubo_buf[idx]);
                GLint64 ustart = (ubuf != 0u && st->ubo_start[idx] >= 0 && st->ubo_size[idx] > 0 && g_gl.BindBufferRange)
                    ? st->ubo_start[idx] : 0;
                GLint64 usize = (ubuf != 0u && st->ubo_start[idx] >= 0 && st->ubo_size[idx] > 0 && g_gl.BindBufferRange)
                    ? st->ubo_size[idx] : 0;
                if (active && (g_gl_cache.ubo_valid_mask & ubit) != 0u &&
                    g_gl_cache.ubo_buf[idx] == ubuf &&
                    g_gl_cache.ubo_start[idx] == ustart &&
                    g_gl_cache.ubo_size[idx] == usize) {
                    g_gl_cache.calls_saved++;
                    continue;
                }
                if (usize > 0 && g_gl.BindBufferRange) {
                    g_gl.BindBufferRange(
                        GL_UNIFORM_BUFFER, idx, ubuf,
                        (GLintptr)ustart, (GLsizeiptr)usize
                    );
                } else {
                    g_gl.BindBufferBase(GL_UNIFORM_BUFFER, idx, ubuf);
                }
                g_gl_cache.calls_issued++;
                if (active) {
                    g_gl_cache.ubo_generic = ubuf;
                    g_gl_cache.valid_mask |= MSYS_GLC_UBO_GENERIC;
                    g_gl_cache.ubo_buf[idx] = ubuf;
                    g_gl_cache.ubo_start[idx] = ustart;
                    g_gl_cache.ubo_size[idx] = usize;
                    g_gl_cache.ubo_valid_mask = (uint16_t)(g_gl_cache.ubo_valid_mask | ubit);
                }
            }
        }
        if ((dirty & MSYS_GLS_UBO_GENERIC) != 0ull && g_gl.BindBuffer) {
            GLuint orig_ubo = msys_u32_id(st->ubo_generic);
            if (!active || (g_gl_cache.valid_mask & MSYS_GLC_UBO_GENERIC) == 0u ||
                g_gl_cache.ubo_generic != orig_ubo) {
                g_gl.BindBuffer(GL_UNIFORM_BUFFER, orig_ubo);
                g_gl_cache.calls_issued++;
                if (active) {
                    g_gl_cache.ubo_generic = orig_ubo;
                    g_gl_cache.valid_mask |= MSYS_GLC_UBO_GENERIC;
                }
            } else {
                g_gl_cache.calls_saved++;
            }
        }
        if ((dirty & MSYS_GLS_VAO) != 0u && g_gl.BindVertexArray) {
            GLuint orig_vao = msys_u32_id(st->vao);
            if (!active || (g_gl_cache.valid_mask & MSYS_GLC_VAO) == 0u ||
                g_gl_cache.vao != orig_vao) {
                g_gl.BindVertexArray(orig_vao);
                g_gl_cache.calls_issued++;
                g_gl_cache.valid_mask &= ~MSYS_GLC_ELEMENT_BUF;
                if (active) {
                    g_gl_cache.vao = orig_vao;
                    g_gl_cache.valid_mask |= MSYS_GLC_VAO;
                }
            } else {
                g_gl_cache.calls_saved++;
            }
        }
        if ((dirty & MSYS_GLS_ELEMENT_BUF) != 0u && g_gl.BindBuffer &&
            (st->vao != 0 || !g_gl.is_core_profile)) {
            GLuint orig_ebo = msys_u32_id(st->element_buf);
            if (!active || (g_gl_cache.valid_mask & MSYS_GLC_ELEMENT_BUF) == 0u ||
                g_gl_cache.element_buf != orig_ebo) {
                g_gl.BindBuffer(GL_ELEMENT_ARRAY_BUFFER, orig_ebo);
                g_gl_cache.calls_issued++;
                if (active) {
                    g_gl_cache.element_buf = orig_ebo;
                    g_gl_cache.valid_mask |= MSYS_GLC_ELEMENT_BUF;
                }
            } else {
                g_gl_cache.calls_saved++;
            }
        }
        if ((dirty & MSYS_GLS_ARRAY_BUF) != 0u && g_gl.BindBuffer) {
            GLuint orig_vbo = msys_u32_id(st->array_buf);
            if (!active || (g_gl_cache.valid_mask & MSYS_GLC_ARRAY_BUF) == 0u ||
                g_gl_cache.array_buf != orig_vbo) {
                g_gl.BindBuffer(GL_ARRAY_BUFFER, orig_vbo);
                g_gl_cache.calls_issued++;
                if (active) {
                    g_gl_cache.array_buf = orig_vbo;
                    g_gl_cache.valid_mask |= MSYS_GLC_ARRAY_BUF;
                }
            } else {
                g_gl_cache.calls_saved++;
            }
        }
        if ((dirty & MSYS_GLS_UNPACK_BUF) != 0ull && g_gl.BindBuffer) {
            msys_restore_buf_slot(
                GL_PIXEL_UNPACK_BUFFER, MSYS_GLC_UNPACK_BUF,
                &g_gl_cache.unpack_buf, st->unpack_buf, active
            );
        }
        if ((dirty & MSYS_GLS_DRAW_INDIRECT_BUF) != 0ull && g_gl.BindBuffer) {
            msys_restore_buf_slot(
                GL_DRAW_INDIRECT_BUFFER, MSYS_GLC_DRAW_INDIRECT_BUF,
                &g_gl_cache.draw_indirect_buf, st->draw_indirect_buf, active
            );
        }
        if ((dirty & MSYS_GLS_COPY_READ_BUF) != 0ull && g_gl.BindBuffer) {
            msys_restore_buf_slot(
                GL_COPY_READ_BUFFER, MSYS_GLC_COPY_READ_BUF,
                &g_gl_cache.copy_read_buf, st->copy_read_buf, active
            );
        }
        if ((dirty & MSYS_GLS_COPY_WRITE_BUF) != 0ull && g_gl.BindBuffer) {
            msys_restore_buf_slot(
                GL_COPY_WRITE_BUFFER, MSYS_GLC_COPY_WRITE_BUF,
                &g_gl_cache.copy_write_buf, st->copy_write_buf, active
            );
        }
        if ((dirty & MSYS_GLS_PROGRAM) != 0u && g_gl.UseProgram) {
            GLuint orig_prog = msys_u32_id(st->program);
            if (!active || (g_gl_cache.valid_mask & MSYS_GLC_PROGRAM) == 0u ||
                g_gl_cache.program != orig_prog) {
                g_gl.UseProgram(orig_prog);
                g_gl_cache.calls_issued++;
                if (active) {
                    g_gl_cache.program = orig_prog;
                    g_gl_cache.valid_mask |= MSYS_GLC_PROGRAM;
                }
            } else {
                g_gl_cache.calls_saved++;
            }
        }
        if ((dirty & (MSYS_GLS_DRAW_FBO | MSYS_GLS_READ_FBO)) != 0ull && g_gl.BindFramebuffer) {
            int dirty_d = (dirty & MSYS_GLS_DRAW_FBO) != 0ull;
            int dirty_r = (dirty & MSYS_GLS_READ_FBO) != 0ull;
            GLuint orig_dfbo = dirty_d ? msys_u32_id(st->draw_fbo) : 0u;
            GLuint orig_rfbo = dirty_r ? msys_u32_id(st->read_fbo) : 0u;
            int need_d = dirty_d && (!active ||
                (g_gl_cache.valid_mask & MSYS_GLC_DRAW_FBO) == 0u ||
                g_gl_cache.fbo != orig_dfbo);
            int need_r = dirty_r && (!active ||
                (g_gl_cache.valid_mask & MSYS_GLC_READ_FBO) == 0u ||
                g_gl_cache.read_fbo != orig_rfbo);
            if (dirty_d && !need_d) g_gl_cache.calls_saved++;
            if (dirty_r && !need_r) g_gl_cache.calls_saved++;
            if (need_d && need_r && orig_dfbo == orig_rfbo) {
                g_gl.BindFramebuffer(GL_FRAMEBUFFER, orig_dfbo);
                g_gl_cache.calls_issued++;
                if (active) {
                    g_gl_cache.fbo = orig_dfbo;
                    g_gl_cache.read_fbo = orig_rfbo;
                    g_gl_cache.valid_mask |= (MSYS_GLC_DRAW_FBO | MSYS_GLC_READ_FBO);
                }
            } else {
                if (need_d) {
                    g_gl.BindFramebuffer(GL_DRAW_FRAMEBUFFER, orig_dfbo);
                    g_gl_cache.calls_issued++;
                    if (active) {
                        g_gl_cache.fbo = orig_dfbo;
                        g_gl_cache.valid_mask |= MSYS_GLC_DRAW_FBO;
                    }
                }
                if (need_r) {
                    g_gl.BindFramebuffer(GL_READ_FRAMEBUFFER, orig_rfbo);
                    g_gl_cache.calls_issued++;
                    if (active) {
                        g_gl_cache.read_fbo = orig_rfbo;
                        g_gl_cache.valid_mask |= MSYS_GLC_READ_FBO;
                    }
                }
            }
        }
        if ((dirty & MSYS_GLS_VIEWPORT) != 0ull &&
            (msys_has_indexed_viewport() || g_gl.Viewport) &&
            st->viewport[2] >= 0.0f && st->viewport[3] >= 0.0f) {
            if (!active || (g_gl_cache.valid_mask & MSYS_GLC_VIEWPORT) == 0ull ||
                g_gl_cache.viewport[0] != st->viewport[0] ||
                g_gl_cache.viewport[1] != st->viewport[1] ||
                g_gl_cache.viewport[2] != st->viewport[2] ||
                g_gl_cache.viewport[3] != st->viewport[3]) {
                msys_viewport_set(st->viewport[0], st->viewport[1], st->viewport[2], st->viewport[3]);
                g_gl_cache.calls_issued++;
                if (active) {
                    memcpy(g_gl_cache.viewport, st->viewport, sizeof(g_gl_cache.viewport));
                    g_gl_cache.valid_mask |= MSYS_GLC_VIEWPORT;
                }
            } else {
                g_gl_cache.calls_saved++;
            }
        }
        if ((dirty & MSYS_GLS_SCISSOR_TEST) != 0u) {
            msys_restore_cap(GL_SCISSOR_TEST, MSYS_GLC_SCISSOR_ENABLED, &g_gl_cache.scissor_enabled, st->scissor_test, active);
        }
        if ((dirty & MSYS_GLS_BLEND) != 0u) {
            g_gl_cache.idx_blend_valid_mask = 0u;
            int used_indexed = 0;
            if (st->blend_indexed && g_gl.Enablei && g_gl.Disablei && st->blend_buffer_count > 1) {
                int cnt = st->blend_buffer_count;
                if (cnt > MSYS_GL_STATE_DRAW_BUFFERS) cnt = MSYS_GL_STATE_DRAW_BUFFERS;
                int all_eq = 1;
                for (int bi = 1; bi < cnt; bi++) {
                    if (st->blend_i[bi] != st->blend_i[0]) {
                        all_eq = 0;
                        break;
                    }
                }
                int covers_all_hw = (g_gl.hw_draw_buffer_count > 0 && g_gl.hw_draw_buffer_count <= cnt);
                int has_global = st->blend ? (g_gl.Enable != NULL) : (g_gl.Disable != NULL);
                if (!all_eq || !covers_all_hw || !has_global) {
                    for (int bi = 0; bi < cnt; bi++) {
                        if (st->blend_i[bi]) {
                            g_gl.Enablei(GL_BLEND, (GLuint)bi);
                        } else {
                            g_gl.Disablei(GL_BLEND, (GLuint)bi);
                        }
                        g_gl_cache.calls_issued++;
                    }
                    g_gl_cache.valid_mask &= ~MSYS_GLC_BLEND_ENABLED;
                    used_indexed = 1;
                }
            }
            if (!used_indexed) {
                msys_restore_cap(GL_BLEND, MSYS_GLC_BLEND_ENABLED, &g_gl_cache.blend_enabled, st->blend, active);
            }
        }
        if ((dirty & MSYS_GLS_BLEND_FUNC) != 0u) {
            g_gl_cache.idx_blend_func_valid_mask = 0u;
            int used_indexed = 0;
            if (st->blend_func_indexed && msys_has_indexed_blend_func() && st->draw_buffer_count > 1) {
                int cnt = st->draw_buffer_count;
                if (cnt > MSYS_GL_MAX_DRAW_BUFFERS) cnt = MSYS_GL_MAX_DRAW_BUFFERS;
                int all_eq = 1;
                for (int bi = 1; bi < cnt; bi++) {
                    if (st->blend_src_rgb_i[bi] != st->blend_src_rgb_i[0] ||
                        st->blend_dst_rgb_i[bi] != st->blend_dst_rgb_i[0] ||
                        st->blend_src_a_i[bi] != st->blend_src_a_i[0] ||
                        st->blend_dst_a_i[bi] != st->blend_dst_a_i[0]) {
                        all_eq = 0;
                        break;
                    }
                }
                int covers_all_hw = (g_gl.hw_draw_buffer_count > 0 && g_gl.hw_draw_buffer_count <= cnt);
                int has_global = (g_gl.BlendFuncSeparate != NULL) ||
                    (g_gl.BlendFunc != NULL &&
                     st->blend_src_rgb == st->blend_src_a &&
                     st->blend_dst_rgb == st->blend_dst_a);
                if (!all_eq || !covers_all_hw || !has_global) {
                    for (int bi = 0; bi < cnt; bi++) {
                        if (st->blend_src_rgb_i[bi] >= 0 && st->blend_dst_rgb_i[bi] >= 0 &&
                            st->blend_src_a_i[bi] >= 0 && st->blend_dst_a_i[bi] >= 0) {
                            g_gl.BlendFuncSeparatei(
                                (GLuint)bi,
                                (GLenum)st->blend_src_rgb_i[bi], (GLenum)st->blend_dst_rgb_i[bi],
                                (GLenum)st->blend_src_a_i[bi], (GLenum)st->blend_dst_a_i[bi]
                            );
                            g_gl_cache.calls_issued++;
                        }
                    }
                    g_gl_cache.valid_mask &= ~MSYS_GLC_BLEND_FUNC;
                    used_indexed = 1;
                }
            }
            if (!used_indexed &&
                st->blend_src_rgb >= 0 && st->blend_dst_rgb >= 0 &&
                st->blend_src_a >= 0 && st->blend_dst_a >= 0) {
                GLenum sr = (GLenum)st->blend_src_rgb;
                GLenum dr = (GLenum)st->blend_dst_rgb;
                GLenum sa = (GLenum)st->blend_src_a;
                GLenum da = (GLenum)st->blend_dst_a;
                if (!active || (g_gl_cache.valid_mask & MSYS_GLC_BLEND_FUNC) == 0u ||
                    g_gl_cache.blend_src != sr || g_gl_cache.blend_dst != dr ||
                    g_gl_cache.blend_src_alpha != sa || g_gl_cache.blend_dst_alpha != da) {
                    if (g_gl.BlendFuncSeparate) {
                        g_gl.BlendFuncSeparate(sr, dr, sa, da);
                        g_gl_cache.calls_issued++;
                    } else if (g_gl.BlendFunc) {
                        g_gl.BlendFunc(sr, dr);
                        g_gl_cache.calls_issued++;
                    }
                    if (active) {
                        g_gl_cache.blend_src = sr;
                        g_gl_cache.blend_dst = dr;
                        g_gl_cache.blend_src_alpha = sa;
                        g_gl_cache.blend_dst_alpha = da;
                        g_gl_cache.valid_mask |= MSYS_GLC_BLEND_FUNC;
                    }
                } else {
                    g_gl_cache.calls_saved++;
                }
            }
        }
        if ((dirty & MSYS_GLS_BLEND_EQ) != 0u) {
            int used_indexed = 0;
            if (st->blend_eq_indexed && msys_has_indexed_blend_eq() && st->draw_buffer_count > 1) {
                int cnt = st->draw_buffer_count;
                if (cnt > MSYS_GL_MAX_DRAW_BUFFERS) cnt = MSYS_GL_MAX_DRAW_BUFFERS;
                int all_eq = 1;
                for (int bi = 1; bi < cnt; bi++) {
                    if (st->blend_eq_rgb_i[bi] != st->blend_eq_rgb_i[0] ||
                        st->blend_eq_a_i[bi] != st->blend_eq_a_i[0]) {
                        all_eq = 0;
                        break;
                    }
                }
                // Preserve unsaved draw-buffer slots (>= cnt) by avoiding a global broadcast
                // whenever GL_MAX_DRAW_BUFFERS exceeds the saved snapshot count.
                int covers_all_hw = (g_gl.hw_draw_buffer_count > 0 && g_gl.hw_draw_buffer_count <= cnt);
                int can_indexed = msys_can_set_blend_eq_indexed_all(st->blend_eq_rgb_i, st->blend_eq_a_i, cnt);
                if (can_indexed && (!all_eq || !covers_all_hw || (!g_gl.BlendEquationSeparate && !g_gl.BlendEquation))) {
                    for (int bi = 0; bi < cnt; bi++) {
                        if (st->blend_eq_rgb_i[bi] > 0 && st->blend_eq_a_i[bi] > 0) {
                            msys_set_blend_eq_indexed(
                                (GLuint)bi, (GLenum)st->blend_eq_rgb_i[bi], (GLenum)st->blend_eq_a_i[bi]
                            );
                            g_gl_cache.calls_issued++;
                        }
                    }
                    g_gl_cache.valid_mask &= ~MSYS_GLC_BLEND_EQ;
                    used_indexed = 1;
                }
            }
            if (!used_indexed && (g_gl.BlendEquationSeparate || g_gl.BlendEquation) &&
                st->blend_eq_rgb > 0 && st->blend_eq_a > 0) {
                GLenum er = (GLenum)st->blend_eq_rgb;
                GLenum ea = g_gl.BlendEquationSeparate ? (GLenum)st->blend_eq_a : er;
                if (!active || (g_gl_cache.valid_mask & MSYS_GLC_BLEND_EQ) == 0u ||
                    g_gl_cache.blend_eq_rgb != er || g_gl_cache.blend_eq_alpha != ea) {
                    if (g_gl.BlendEquationSeparate) {
                        g_gl.BlendEquationSeparate(er, ea);
                    } else {
                        g_gl.BlendEquation(er);
                    }
                    g_gl_cache.calls_issued++;
                    if (active) {
                        g_gl_cache.blend_eq_rgb = er;
                        g_gl_cache.blend_eq_alpha = ea;
                        g_gl_cache.valid_mask |= MSYS_GLC_BLEND_EQ;
                    }
                } else {
                    g_gl_cache.calls_saved++;
                }
            }
        }
        if ((dirty & MSYS_GLS_DEPTH_TEST) != 0u) {
            msys_restore_cap(GL_DEPTH_TEST, MSYS_GLC_DEPTH_TEST, &g_gl_cache.depth_test, st->depth_test, active);
        }
        if ((dirty & MSYS_GLS_STENCIL_TEST) != 0ull) {
            msys_restore_cap(
                GL_STENCIL_TEST, MSYS_GLC_STENCIL_TEST,
                &g_gl_cache.stencil_test, st->stencil_test, active
            );
        }
        if ((dirty & MSYS_GLS_DEPTH_MASK) != 0u && g_gl.DepthMask) {
            GLboolean dm = st->depth_mask ? GL_TRUE : GL_FALSE;
            if (!active || (g_gl_cache.valid_mask & MSYS_GLC_DEPTH_MASK) == 0u ||
                g_gl_cache.depth_mask != dm) {
                g_gl.DepthMask(dm);
                g_gl_cache.calls_issued++;
                if (active) {
                    g_gl_cache.depth_mask = dm;
                    g_gl_cache.valid_mask |= MSYS_GLC_DEPTH_MASK;
                }
            } else {
                g_gl_cache.calls_saved++;
            }
        }
        if ((dirty & MSYS_GLS_DEPTH_FUNC) != 0u && g_gl.DepthFunc && st->depth_func != 0) {
            GLenum df = (GLenum)st->depth_func;
            if (!active || (g_gl_cache.valid_mask & MSYS_GLC_DEPTH_FUNC) == 0u ||
                g_gl_cache.depth_func != df) {
                g_gl.DepthFunc(df);
                g_gl_cache.calls_issued++;
                if (active) {
                    g_gl_cache.depth_func = df;
                    g_gl_cache.valid_mask |= MSYS_GLC_DEPTH_FUNC;
                }
            } else {
                g_gl_cache.calls_saved++;
            }
        }
        if ((dirty & MSYS_GLS_CULL_FACE) != 0u) {
            msys_restore_cap(GL_CULL_FACE, MSYS_GLC_CULL_FACE, &g_gl_cache.cull_face, st->cull_face, active);
        }
        if ((dirty & MSYS_GLS_COLOR_MASK) != 0u) {
            int used_indexed = 0;
            if (st->color_mask_indexed && msys_has_indexed_color_mask() && st->color_mask_buffer_count > 1) {
                int cnt = st->color_mask_buffer_count;
                if (cnt > MSYS_GL_STATE_DRAW_BUFFERS) cnt = MSYS_GL_STATE_DRAW_BUFFERS;
                int all_eq = 1;
                for (int bi = 1; bi < cnt && all_eq; bi++) {
                    for (int k = 0; k < 4; k++) {
                        if (st->color_mask_i[bi][k] != st->color_mask_i[0][k]) {
                            all_eq = 0;
                            break;
                        }
                    }
                }
                int covers_all_hw = (g_gl.hw_draw_buffer_count > 0 && g_gl.hw_draw_buffer_count <= cnt);
                if (!all_eq || !covers_all_hw || !g_gl.ColorMask) {
                    for (int bi = 0; bi < cnt; bi++) {
                        g_gl.ColorMaski(
                            (GLuint)bi,
                            st->color_mask_i[bi][0], st->color_mask_i[bi][1],
                            st->color_mask_i[bi][2], st->color_mask_i[bi][3]
                        );
                        g_gl_cache.calls_issued++;
                    }
                    g_gl_cache.valid_mask &= ~MSYS_GLC_COLOR_MASK;
                    used_indexed = 1;
                }
            }
            if (!used_indexed && g_gl.ColorMask) {
                uint8_t cm = msys_pack_color_mask(st->color_mask[0], st->color_mask[1], st->color_mask[2], st->color_mask[3]);
                if (!active || (g_gl_cache.valid_mask & MSYS_GLC_COLOR_MASK) == 0u ||
                    g_gl_cache.color_mask != cm) {
                    g_gl.ColorMask(st->color_mask[0], st->color_mask[1], st->color_mask[2], st->color_mask[3]);
                    g_gl_cache.calls_issued++;
                    if (active) {
                        g_gl_cache.color_mask = cm;
                        g_gl_cache.valid_mask |= MSYS_GLC_COLOR_MASK;
                    }
                } else {
                    g_gl_cache.calls_saved++;
                }
            }
        }
        if ((dirty & MSYS_GLS_SRGB) != 0u) {
            msys_restore_cap(GL_FRAMEBUFFER_SRGB, MSYS_GLC_SRGB, &g_gl_cache.srgb, st->srgb, active);
        }
        if ((dirty & MSYS_GLS_RASTERIZER_DISCARD) != 0ull) {
            msys_restore_cap(
                GL_RASTERIZER_DISCARD, MSYS_GLC_RASTERIZER_DISCARD,
                &g_gl_cache.rasterizer_discard, st->rasterizer_discard, active
            );
        }
        if ((dirty & MSYS_GLS_ALPHA_TEST) != 0ull &&
            st->alpha_test_checked && st->alpha_test) {
            msys_restore_cap(GL_ALPHA_TEST, MSYS_GLC_ALPHA_TEST, &g_gl_cache.alpha_test, GL_TRUE, active);
        }
    }

    g_gl.indexed_dirty_mask = st->prev_indexed_dirty_mask;
    g_state_depth--;
    if (g_state_depth == 0) {
        /* Keep restored cache values intact; msys_cache_active() stays 0 outside
         * save_state and the next depth-0 entry invalidates stale external GL state. */
        g_gl_cache.dirty_mask = 0ull;
        g_gl_cache.tex2d_dirty_mask = 0u;
        g_gl_cache.tex2d_array_dirty_mask = 0u;
    } else {
        const MsysGlState *outer = msys_state_at(g_state_depth - 1);
        g_gl_cache.dirty_mask = outer->dirty_mask;
        g_gl_cache.tex2d_dirty_mask = outer->tex2d_dirty_mask;
        g_gl_cache.tex2d_array_dirty_mask = outer->tex2d_array_dirty_mask;
    }
}

void msys_gl_set_blend(
    int32_t enabled,
    uint32_t src_rgb, uint32_t dst_rgb,
    uint32_t src_alpha, uint32_t dst_alpha
) {
    if (!g_gl.ready) return;
    if (enabled != 0) {
        msys_cache_set_cap(GL_BLEND, GL_TRUE);
        msys_cache_blend_func_separate(
            (GLenum)src_rgb, (GLenum)dst_rgb,
            (GLenum)src_alpha, (GLenum)dst_alpha,
            0
        );
        if (g_state_depth > 0 && g_state_overflow == 0 &&
            g_gl.draw_buffer_count > 1 && msys_has_indexed_blend_eq()) {
            msys_cache_blend_eq_add_all_scoped();
        } else {
            msys_cache_blend_eq_separate(GL_FUNC_ADD, GL_FUNC_ADD);
        }
    } else {
        msys_cache_set_cap(GL_BLEND, GL_FALSE);
    }
}

void msys_gl_set_depth_state(int32_t test_enabled, int32_t write_mask) {
    if (!g_gl.ready) return;
    msys_cache_set_cap(GL_DEPTH_TEST, test_enabled != 0 ? GL_TRUE : GL_FALSE);
    if (test_enabled != 0) {
        msys_cache_depth_func(GL_LEQUAL);
    }
    msys_cache_depth_mask(write_mask != 0 ? GL_TRUE : GL_FALSE);
}

void msys_gl_set_cull_face(int32_t enabled) {
    if (!g_gl.ready) return;
    msys_cache_set_cap(GL_CULL_FACE, enabled != 0 ? GL_TRUE : GL_FALSE);
}

void msys_gl_color_mask(bool r, bool g, bool b, bool a) {
    if (!g_gl.ready) return;
    msys_cache_color_mask(
        r ? GL_TRUE : GL_FALSE,
        g ? GL_TRUE : GL_FALSE,
        b ? GL_TRUE : GL_FALSE,
        a ? GL_TRUE : GL_FALSE
    );
}

static int msys_valid_blend_factor(uint32_t f) {
    switch (f) {
        case 0u:      /* GL_ZERO */
        case 1u:      /* GL_ONE */
        case 0x0300u: /* GL_SRC_COLOR */
        case 0x0301u: /* GL_ONE_MINUS_SRC_COLOR */
        case 0x0302u: /* GL_SRC_ALPHA */
        case 0x0303u: /* GL_ONE_MINUS_SRC_ALPHA */
        case 0x0304u: /* GL_DST_ALPHA */
        case 0x0305u: /* GL_ONE_MINUS_DST_ALPHA */
        case 0x0306u: /* GL_DST_COLOR */
        case 0x0307u: /* GL_ONE_MINUS_DST_COLOR */
        case 0x0308u: /* GL_SRC_ALPHA_SATURATE */
        case 0x8001u: /* GL_CONSTANT_COLOR */
        case 0x8002u: /* GL_ONE_MINUS_CONSTANT_COLOR */
        case 0x8003u: /* GL_CONSTANT_ALPHA */
        case 0x8004u: /* GL_ONE_MINUS_CONSTANT_ALPHA */
        case 0x8589u: /* GL_SRC1_ALPHA */
        case 0x88F9u: /* GL_SRC1_COLOR */
        case 0x88FAu: /* GL_ONE_MINUS_SRC1_COLOR */
        case 0x88FCu: /* GL_ONE_MINUS_SRC1_ALPHA */
            return 1;
        default:
            return 0;
    }
}

int32_t msys_gl_set_draw_buffer_blend(
    uint32_t buf_slot,
    int32_t enabled,
    uint32_t src_rgb, uint32_t dst_rgb,
    uint32_t src_a, uint32_t dst_a
) {
    if (!g_gl.ready || !g_gl.GetError || buf_slot >= (uint32_t)MSYS_GL_MAX_DRAW_BUFFERS) {
        return -1;
    }
    if (g_gl.hw_draw_buffer_count > 0 && buf_slot >= (uint32_t)g_gl.hw_draw_buffer_count) {
        return -1;
    }
    if (enabled != 0 &&
        (!msys_valid_blend_factor(src_rgb) || !msys_valid_blend_factor(dst_rgb) ||
         !msys_valid_blend_factor(src_a) || !msys_valid_blend_factor(dst_a))) {
        return -1;
    }
    const int have_all_indexed_write =
        g_gl.BlendFuncSeparatei && g_gl.Enablei && g_gl.Disablei;
    const int have_all_indexed_query =
        g_gl.IsEnabledi && g_gl.GetIntegeri_v;
    const int have_any_indexed_blend =
        g_gl.BlendFuncSeparatei || g_gl.Enablei || g_gl.Disablei ||
        g_gl.IsEnabledi || g_gl.GetIntegeri_v;
    if (g_state_depth > 0 && g_gl.draw_buffer_count > 1 &&
        !(have_all_indexed_write && have_all_indexed_query) &&
        have_any_indexed_blend) {
        /* Reject partial indexed blend proc subsets inside saved state when
         * multiple draw buffers exist so scalar fallback cannot clobber other
         * slots while save/restore tracks only slot 0 (or vice versa). */
        return -1;
    }
    if (!have_all_indexed_write) {
        if (enabled != 0) {
            if (!g_gl.Enable || !g_gl.BlendFuncSeparate) return -1;
        } else {
            if (!g_gl.Disable) return -1;
        }
        if (g_state_depth > 0) {
            msys_state_save_slot(MSYS_GLS_BLEND);
            if (enabled != 0) {
                msys_state_save_slot(MSYS_GLS_BLEND_FUNC);
            }
        }
        msys_gl_set_blend(enabled, src_rgb, dst_rgb, src_a, dst_a);
        return 0;
    }

    if (g_state_depth > 0 && !have_all_indexed_query) {
        return -1;
    }

    const int active = msys_cache_active();
    const GLboolean norm = enabled != 0 ? GL_TRUE : GL_FALSE;
    const uint8_t sbit = (uint8_t)(1u << buf_slot);

    int need_enable_call = 1;
    if (active) {
        if ((g_gl_cache.valid_mask & MSYS_GLC_BLEND_ENABLED) != 0ull &&
            g_gl_cache.blend_enabled == norm) {
            need_enable_call = 0;
        } else if ((g_gl_cache.idx_blend_valid_mask & sbit) != 0u &&
                   g_gl_cache.idx_blend_enabled[buf_slot] == norm) {
            need_enable_call = 0;
        }
    }
    int need_func_call = (enabled != 0) ? 1 : 0;
    if (need_func_call && active) {
        if ((g_gl_cache.valid_mask & MSYS_GLC_BLEND_FUNC) != 0ull &&
            g_gl_cache.blend_src == (GLenum)src_rgb &&
            g_gl_cache.blend_dst == (GLenum)dst_rgb &&
            g_gl_cache.blend_src_alpha == (GLenum)src_a &&
            g_gl_cache.blend_dst_alpha == (GLenum)dst_a) {
            need_func_call = 0;
        } else if ((g_gl_cache.idx_blend_func_valid_mask & sbit) != 0u &&
                   g_gl_cache.idx_blend_src_rgb[buf_slot] == (GLenum)src_rgb &&
                   g_gl_cache.idx_blend_dst_rgb[buf_slot] == (GLenum)dst_rgb &&
                   g_gl_cache.idx_blend_src_a[buf_slot] == (GLenum)src_a &&
                   g_gl_cache.idx_blend_dst_a[buf_slot] == (GLenum)dst_a) {
            need_func_call = 0;
        }
    }

    if (!need_enable_call && !need_func_call) {
        g_gl_cache.calls_saved++;
        return 0;
    }

    if (g_state_depth > 0) {
        if (need_enable_call) {
            msys_state_save_slot_ex(MSYS_GLS_BLEND, 1);
        }
        if (need_func_call) {
            msys_state_save_slot_ex(MSYS_GLS_BLEND_FUNC, 1);
        }
    }

    if (need_enable_call) {
        if (norm) {
            g_gl.Enablei(GL_BLEND, (GLuint)buf_slot);
        } else {
            g_gl.Disablei(GL_BLEND, (GLuint)buf_slot);
        }
        g_gl_cache.calls_issued++;
        if (active) {
            if ((g_gl_cache.valid_mask & MSYS_GLC_BLEND_ENABLED) != 0ull) {
                GLboolean prev_all = g_gl_cache.blend_enabled;
                for (uint32_t i = 0u; i < (uint32_t)MSYS_GL_MAX_DRAW_BUFFERS; i++) {
                    g_gl_cache.idx_blend_enabled[i] = prev_all;
                }
                g_gl_cache.idx_blend_valid_mask = 0xFFu;
                g_gl_cache.valid_mask &= ~MSYS_GLC_BLEND_ENABLED;
                g_gl_cache.invalidations++;
            }
            g_gl_cache.idx_blend_enabled[buf_slot] = norm;
            g_gl_cache.idx_blend_valid_mask = (uint8_t)(g_gl_cache.idx_blend_valid_mask | sbit);
        }
        g_gl.indexed_dirty_mask |= MSYS_GLS_BLEND;
        msys_state_mark_dirty(MSYS_GLS_BLEND);
    } else {
        g_gl_cache.calls_saved++;
    }

    if (need_func_call) {
        g_gl.BlendFuncSeparatei(
            (GLuint)buf_slot,
            (GLenum)src_rgb, (GLenum)dst_rgb,
            (GLenum)src_a, (GLenum)dst_a
        );
        g_gl_cache.calls_issued++;
        if (active) {
            if ((g_gl_cache.valid_mask & MSYS_GLC_BLEND_FUNC) != 0ull) {
                for (uint32_t i = 0u; i < (uint32_t)MSYS_GL_MAX_DRAW_BUFFERS; i++) {
                    g_gl_cache.idx_blend_src_rgb[i] = g_gl_cache.blend_src;
                    g_gl_cache.idx_blend_dst_rgb[i] = g_gl_cache.blend_dst;
                    g_gl_cache.idx_blend_src_a[i] = g_gl_cache.blend_src_alpha;
                    g_gl_cache.idx_blend_dst_a[i] = g_gl_cache.blend_dst_alpha;
                }
                g_gl_cache.idx_blend_func_valid_mask = 0xFFu;
                g_gl_cache.valid_mask &= ~MSYS_GLC_BLEND_FUNC;
                g_gl_cache.invalidations++;
            }
            g_gl_cache.idx_blend_src_rgb[buf_slot] = (GLenum)src_rgb;
            g_gl_cache.idx_blend_dst_rgb[buf_slot] = (GLenum)dst_rgb;
            g_gl_cache.idx_blend_src_a[buf_slot] = (GLenum)src_a;
            g_gl_cache.idx_blend_dst_a[buf_slot] = (GLenum)dst_a;
            g_gl_cache.idx_blend_func_valid_mask = (uint8_t)(g_gl_cache.idx_blend_func_valid_mask | sbit);
        }
        g_gl.indexed_dirty_mask |= MSYS_GLS_BLEND_FUNC;
        msys_state_mark_dirty(MSYS_GLS_BLEND_FUNC);
    } else if (enabled != 0) {
        g_gl_cache.calls_saved++;
    }
    return 0;
}

void msys_gl_reset_draw_buffer_blend_and_mask(uint32_t max_buffers) {
    if (!g_gl.ready) return;
    uint32_t n = (max_buffers == 0u) ? MSYS_GL_RESET_DRAW_BUFFERS_DEFAULT : max_buffers;
    if (n > MSYS_GL_RESET_DRAW_BUFFERS_MAX) {
        n = MSYS_GL_RESET_DRAW_BUFFERS_MAX;
    }
    int hw_db = g_gl.hw_draw_buffer_count;
    if (hw_db <= 0 && g_gl.GetIntegerv) {
        GLint queried = 0;
        g_gl.GetIntegerv(GL_MAX_DRAW_BUFFERS, &queried);
        if (queried > 0) hw_db = (int)queried;
    }
    if (hw_db > 0 && n > (uint32_t)hw_db) {
        n = (uint32_t)hw_db;
    }

    const int active = msys_cache_active();
    const int allow_indexed = (!g_gl.is_gles && g_gl.gl_major >= 3) ? 1 : 0;
    const int use_disablei = (allow_indexed && g_gl.Disablei != NULL) ? 1 : 0;
    const int use_colormaski = (allow_indexed && g_gl.ColorMaski != NULL) ? 1 : 0;
    const int covers_all_hw = (hw_db > 0 && n >= (uint32_t)hw_db) ? 1 : 0;

    if (use_disablei || g_gl.Disable != NULL) {
        if (active && (g_gl_cache.valid_mask & MSYS_GLC_BLEND_ENABLED) != 0ull &&
            g_gl_cache.blend_enabled == GL_FALSE) {
            g_gl_cache.calls_saved++;
        } else {
            if (g_state_depth > 0) {
                msys_state_save_slot_ex(MSYS_GLS_BLEND, 0);
            }
            if (use_disablei) {
                for (uint32_t i = 0u; i < n; i++) {
                    g_gl.Disablei(GL_BLEND, (GLuint)i);
                }
                g_gl_cache.calls_issued += (uint64_t)n;
                g_gl_cache.idx_blend_valid_mask = 0u;
                if (covers_all_hw) {
                    if (active) {
                        g_gl_cache.blend_enabled = GL_FALSE;
                        g_gl_cache.valid_mask |= MSYS_GLC_BLEND_ENABLED;
                    }
                    g_gl.indexed_dirty_mask &= ~MSYS_GLS_BLEND;
                } else {
                    if ((g_gl_cache.valid_mask & MSYS_GLC_BLEND_ENABLED) != 0ull) {
                        g_gl_cache.valid_mask &= ~MSYS_GLC_BLEND_ENABLED;
                        g_gl_cache.invalidations++;
                    }
                    g_gl.indexed_dirty_mask |= MSYS_GLS_BLEND;
                }
            } else {
                g_gl.Disable(GL_BLEND);
                g_gl_cache.calls_issued++;
                g_gl_cache.idx_blend_valid_mask = 0u;
                if (active) {
                    g_gl_cache.blend_enabled = GL_FALSE;
                    g_gl_cache.valid_mask |= MSYS_GLC_BLEND_ENABLED;
                }
                g_gl.indexed_dirty_mask &= ~MSYS_GLS_BLEND;
            }
            msys_state_mark_dirty(MSYS_GLS_BLEND);
        }
    }

    if (use_colormaski || g_gl.ColorMask != NULL) {
        if (active && (g_gl_cache.valid_mask & MSYS_GLC_COLOR_MASK) != 0ull &&
            g_gl_cache.color_mask == 0x0Fu) {
            g_gl_cache.calls_saved++;
            return;
        }
        if (g_state_depth > 0) {
            msys_state_save_slot_ex(MSYS_GLS_COLOR_MASK, 0);
        }
        if (use_colormaski) {
            for (uint32_t i = 0u; i < n; i++) {
                g_gl.ColorMaski((GLuint)i, GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
            }
            g_gl_cache.calls_issued += (uint64_t)n;
            if (covers_all_hw) {
                if (active) {
                    g_gl_cache.color_mask = 0x0Fu;
                    g_gl_cache.valid_mask |= MSYS_GLC_COLOR_MASK;
                }
                g_gl.indexed_dirty_mask &= ~MSYS_GLS_COLOR_MASK;
            } else {
                if ((g_gl_cache.valid_mask & MSYS_GLC_COLOR_MASK) != 0ull) {
                    g_gl_cache.valid_mask &= ~MSYS_GLC_COLOR_MASK;
                    g_gl_cache.invalidations++;
                }
                g_gl.indexed_dirty_mask |= MSYS_GLS_COLOR_MASK;
            }
        } else {
            g_gl.ColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
            g_gl_cache.calls_issued++;
            if (active) {
                g_gl_cache.color_mask = 0x0Fu;
                g_gl_cache.valid_mask |= MSYS_GLC_COLOR_MASK;
            }
            g_gl.indexed_dirty_mask &= ~MSYS_GLS_COLOR_MASK;
        }
        msys_state_mark_dirty(MSYS_GLS_COLOR_MASK);
    }
}

static void msys_unpack_save_reset(MsysUnpackState *u) {
    memset(u, 0, sizeof(*u));
    u->alignment = 4;
    g_gl.GetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING, &u->pbo);
    g_gl.GetIntegerv(GL_UNPACK_ALIGNMENT, &u->alignment);
    g_gl.GetIntegerv(GL_UNPACK_ROW_LENGTH, &u->row_length);
    g_gl.GetIntegerv(GL_UNPACK_SKIP_ROWS, &u->skip_rows);
    g_gl.GetIntegerv(GL_UNPACK_SKIP_PIXELS, &u->skip_pixels);
    g_gl.GetIntegerv(GL_UNPACK_IMAGE_HEIGHT, &u->image_height);
    g_gl.GetIntegerv(GL_UNPACK_SKIP_IMAGES, &u->skip_images);

    if (g_gl.BindBuffer) g_gl.BindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
    if (g_gl.PixelStorei) {
        g_gl.PixelStorei(GL_UNPACK_ALIGNMENT, 1);
        g_gl.PixelStorei(GL_UNPACK_ROW_LENGTH, 0);
        g_gl.PixelStorei(GL_UNPACK_SKIP_ROWS, 0);
        g_gl.PixelStorei(GL_UNPACK_SKIP_PIXELS, 0);
        g_gl.PixelStorei(GL_UNPACK_IMAGE_HEIGHT, 0);
        g_gl.PixelStorei(GL_UNPACK_SKIP_IMAGES, 0);
    }
}

static void msys_unpack_restore(const MsysUnpackState *u) {
    if (g_gl.PixelStorei) {
        GLint align = (u->alignment == 1 || u->alignment == 2 || u->alignment == 4 || u->alignment == 8)
            ? u->alignment : 4;
        g_gl.PixelStorei(GL_UNPACK_ALIGNMENT, align);
        g_gl.PixelStorei(GL_UNPACK_ROW_LENGTH, u->row_length >= 0 ? u->row_length : 0);
        g_gl.PixelStorei(GL_UNPACK_SKIP_ROWS, u->skip_rows >= 0 ? u->skip_rows : 0);
        g_gl.PixelStorei(GL_UNPACK_SKIP_PIXELS, u->skip_pixels >= 0 ? u->skip_pixels : 0);
        g_gl.PixelStorei(GL_UNPACK_IMAGE_HEIGHT, u->image_height >= 0 ? u->image_height : 0);
        g_gl.PixelStorei(GL_UNPACK_SKIP_IMAGES, u->skip_images >= 0 ? u->skip_images : 0);
    }
    if (g_gl.BindBuffer) g_gl.BindBuffer(GL_PIXEL_UNPACK_BUFFER, msys_u32_id(u->pbo));
}

/* Saves pixel unpack state and guarantees GL_PIXEL_UNPACK_BUFFER is unbound to
 * 0 before returning 1. Fails closed (returns 0) on missing procs, GL errors,
 * or a non-zero binding after unbinding so a NULL texture data pointer can
 * never be interpreted as byte offset 0 of an active unpack PBO. */
static int msys_unpack_save_reset_checked(MsysUnpackState *u) {
    if (!u || !g_gl.GetError || !g_gl.GetIntegerv || !g_gl.BindBuffer) return 0;

    MsysUnpackState saved;
    memset(&saved, 0, sizeof(saved));
    saved.alignment = 4;

    msys_drain_errors();
    GLint prev_pbo = -1;
    g_gl.GetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING, &prev_pbo);
    if (msys_gl_take_error() != GL_NO_ERROR || prev_pbo < 0) return 0;
    saved.pbo = prev_pbo;

    g_gl.GetIntegerv(GL_UNPACK_ALIGNMENT, &saved.alignment);
    g_gl.GetIntegerv(GL_UNPACK_ROW_LENGTH, &saved.row_length);
    g_gl.GetIntegerv(GL_UNPACK_SKIP_ROWS, &saved.skip_rows);
    g_gl.GetIntegerv(GL_UNPACK_SKIP_PIXELS, &saved.skip_pixels);
    g_gl.GetIntegerv(GL_UNPACK_IMAGE_HEIGHT, &saved.image_height);
    g_gl.GetIntegerv(GL_UNPACK_SKIP_IMAGES, &saved.skip_images);
    if (msys_gl_take_error() != GL_NO_ERROR) return 0;

    if (prev_pbo != 0) {
        g_gl.BindBuffer(GL_PIXEL_UNPACK_BUFFER, 0);
        if (msys_gl_take_error() != GL_NO_ERROR) return 0;
        GLint cur_pbo = -1;
        g_gl.GetIntegerv(GL_PIXEL_UNPACK_BUFFER_BINDING, &cur_pbo);
        if (msys_gl_take_error() != GL_NO_ERROR || cur_pbo != 0) {
            /* Rebind prev_pbo on every verification failure: a failing query
             * can leave cur_pbo at -1 even after unbinding to 0 succeeded. */
            g_gl.BindBuffer(GL_PIXEL_UNPACK_BUFFER, (GLuint)prev_pbo);
            (void)msys_gl_take_error();
            return 0;
        }
    }
    if (g_gl.PixelStorei) {
        g_gl.PixelStorei(GL_UNPACK_ALIGNMENT, 1);
        g_gl.PixelStorei(GL_UNPACK_ROW_LENGTH, 0);
        g_gl.PixelStorei(GL_UNPACK_SKIP_ROWS, 0);
        g_gl.PixelStorei(GL_UNPACK_SKIP_PIXELS, 0);
        g_gl.PixelStorei(GL_UNPACK_IMAGE_HEIGHT, 0);
        g_gl.PixelStorei(GL_UNPACK_SKIP_IMAGES, 0);
        if (msys_gl_take_error() != GL_NO_ERROR) {
            msys_unpack_restore(&saved);
            (void)msys_gl_take_error();
            return 0;
        }
    }
    *u = saved;
    return 1;
}

static void msys_pack_save_reset(MsysPackState *p) {
    memset(p, 0, sizeof(*p));
    p->alignment = 4;
    if (g_gl.GetIntegerv) {
        g_gl.GetIntegerv(GL_PIXEL_PACK_BUFFER_BINDING, &p->pbo);
        g_gl.GetIntegerv(GL_PACK_ALIGNMENT, &p->alignment);
        g_gl.GetIntegerv(GL_PACK_ROW_LENGTH, &p->row_length);
        g_gl.GetIntegerv(GL_PACK_SKIP_ROWS, &p->skip_rows);
        g_gl.GetIntegerv(GL_PACK_SKIP_PIXELS, &p->skip_pixels);
    }
    if (g_gl.PixelStorei) {
        g_gl.PixelStorei(GL_PACK_ALIGNMENT, 1);
        g_gl.PixelStorei(GL_PACK_ROW_LENGTH, 0);
        g_gl.PixelStorei(GL_PACK_SKIP_ROWS, 0);
        g_gl.PixelStorei(GL_PACK_SKIP_PIXELS, 0);
    }
}

static void msys_pack_restore_modes(const MsysPackState *p) {
    if (!g_gl.PixelStorei) return;
    GLint safe_align = (p->alignment == 1 || p->alignment == 2 ||
                        p->alignment == 4 || p->alignment == 8)
        ? p->alignment : 4;
    g_gl.PixelStorei(GL_PACK_ALIGNMENT, safe_align);
    g_gl.PixelStorei(GL_PACK_ROW_LENGTH, p->row_length >= 0 ? p->row_length : 0);
    g_gl.PixelStorei(GL_PACK_SKIP_ROWS, p->skip_rows >= 0 ? p->skip_rows : 0);
    g_gl.PixelStorei(GL_PACK_SKIP_PIXELS, p->skip_pixels >= 0 ? p->skip_pixels : 0);
}

int32_t msys_gl_vendor_info(uint8_t *out, size_t out_len) {
    if (!g_gl.ready) return -1;
    const char *v = (const char *)g_gl.GetString(GL_VENDOR);
    const char *r = (const char *)g_gl.GetString(GL_RENDERER);
    const char *ver = (const char *)g_gl.GetString(GL_VERSION);
    char buf[512];
    int n = snprintf(buf, sizeof(buf), "%s | %s | %s",
        v ? v : "unknown", r ? r : "unknown", ver ? ver : "unknown");
    if (n < 0) return -1;
    size_t len = (size_t)n < sizeof(buf) ? (size_t)n : sizeof(buf) - 1;
    return msys_write_slice(out, out_len, buf, len);
}

static GLuint msys_compile_shader(GLenum stage, const uint8_t *src, size_t len, uint8_t *err, size_t err_len) {
    if (!src || len == 0 || len > (size_t)INT32_MAX) return 0;
    if (!g_gl.ShaderSource || !g_gl.CompileShader || !g_gl.GetShaderiv || !g_gl.DeleteShader) return 0;
    GLuint sh = g_gl.CreateShader(stage);
    if (!sh) return 0;
    const GLchar *ptrs[1] = { (const GLchar *)src };
    GLint lens[1] = { (GLint)len };
    g_gl.ShaderSource(sh, 1, ptrs, lens);
    g_gl.CompileShader(sh);
    GLint ok = 0;
    g_gl.GetShaderiv(sh, GL_COMPILE_STATUS, &ok);
    if (!ok) {
        if (err && err_len > 0 && g_gl.GetShaderInfoLog) {
            GLsizei written = 0;
            GLsizei cap = err_len > (size_t)INT32_MAX ? INT32_MAX : (GLsizei)err_len;
            g_gl.GetShaderInfoLog(sh, cap, &written, (GLchar *)err);
            msys_null_term_log(err, err_len, written);
        }
        g_gl.DeleteShader(sh);
        return 0;
    }
    return sh;
}

uint32_t msys_gl_compile_program_geom(
    const uint8_t *vsh, size_t vsh_len,
    const uint8_t *gsh, size_t gsh_len,
    const uint8_t *fsh, size_t fsh_len,
    uint8_t *log_out, size_t log_cap
) {
    if (log_out && log_cap > 0u) log_out[0] = 0u;
    if (!g_gl.ready || !g_gl.GetError || !g_gl.CreateShader || !g_gl.CreateProgram || !g_gl.AttachShader ||
        !g_gl.DetachShader || !g_gl.LinkProgram || !g_gl.GetProgramiv ||
        !g_gl.DeleteShader || !g_gl.DeleteProgram) {
        return 0u;
    }
    GLuint vs = msys_compile_shader(GL_VERTEX_SHADER, vsh, vsh_len, log_out, log_cap);
    if (!vs) return 0u;

    GLuint gs = 0u;
    if (gsh_len > 0u) {
        gs = msys_compile_shader(GL_GEOMETRY_SHADER, gsh, gsh_len, log_out, log_cap);
        if (!gs) {
            g_gl.DeleteShader(vs);
            return 0u;
        }
    }

    GLuint fs = msys_compile_shader(GL_FRAGMENT_SHADER, fsh, fsh_len, log_out, log_cap);
    if (!fs) {
        if (gs) g_gl.DeleteShader(gs);
        g_gl.DeleteShader(vs);
        return 0u;
    }

    GLuint prog = g_gl.CreateProgram();
    if (!prog) {
        g_gl.DeleteShader(vs);
        if (gs) g_gl.DeleteShader(gs);
        g_gl.DeleteShader(fs);
        return 0u;
    }
    if (g_gl.ProgramParameteri && g_gl.num_binary_formats > 0) {
        g_gl.ProgramParameteri(prog, GL_PROGRAM_BINARY_RETRIEVABLE_HINT, GL_TRUE);
    }
    g_gl.AttachShader(prog, vs);
    if (gs) g_gl.AttachShader(prog, gs);
    g_gl.AttachShader(prog, fs);
    g_gl.LinkProgram(prog);
    g_gl.DetachShader(prog, vs);
    if (gs) g_gl.DetachShader(prog, gs);
    g_gl.DetachShader(prog, fs);
    g_gl.DeleteShader(vs);
    if (gs) g_gl.DeleteShader(gs);
    g_gl.DeleteShader(fs);

    GLint ok = 0;
    g_gl.GetProgramiv(prog, GL_LINK_STATUS, &ok);
    if (!ok) {
        if (log_out && log_cap > 0u && g_gl.GetProgramInfoLog) {
            GLsizei written = 0;
            GLsizei cap = log_cap > (size_t)INT32_MAX ? INT32_MAX : (GLsizei)log_cap;
            g_gl.GetProgramInfoLog(prog, cap, &written, (GLchar *)log_out);
            msys_null_term_log(log_out, log_cap, written);
        }
        g_gl.DeleteProgram(prog);
        return 0u;
    }
    return (uint32_t)prog;
}

uint32_t msys_gl_compile_program(
    const uint8_t *vsh, size_t vsh_len,
    const uint8_t *fsh, size_t fsh_len,
    uint8_t *err_out, size_t err_len
) {
    return msys_gl_compile_program_geom(vsh, vsh_len, NULL, 0u, fsh, fsh_len, err_out, err_len);
}

int64_t msys_gl_get_prog_binary(
    uint32_t prog,
    uint8_t *fmt_out, size_t fmt_len,
    uint8_t *bin_out, size_t bin_len
) {
    if (!g_gl.ready || prog == 0 || g_gl.num_binary_formats <= 0 ||
        !g_gl.GetProgramBinary || !g_gl.GetProgramiv) {
        return 0;
    }
    GLint need = 0;
    g_gl.GetProgramiv(prog, GL_PROGRAM_BINARY_LENGTH, &need);
    if (need <= 0) return 0;
    if (!bin_out || bin_len < (size_t)need) {
        return (int64_t)need;
    }
    GLsizei written = 0;
    GLenum fmt = 0;
    msys_drain_errors();
    g_gl.GetProgramBinary(prog, (GLsizei)need, &written, &fmt, bin_out);
    if ((g_gl.GetError && g_gl.GetError() != GL_NO_ERROR) || written <= 0 || written > (GLsizei)need) {
        return -1;
    }
    if (fmt_out && fmt_len >= 4) {
        fmt_out[0] = (uint8_t)(fmt & 0xFFu);
        fmt_out[1] = (uint8_t)((fmt >> 8) & 0xFFu);
        fmt_out[2] = (uint8_t)((fmt >> 16) & 0xFFu);
        fmt_out[3] = (uint8_t)((fmt >> 24) & 0xFFu);
    }
    return (int64_t)written;
}

uint32_t msys_gl_load_prog_binary(uint32_t fmt, const uint8_t *bin, size_t bin_len) {
    if (!g_gl.ready || g_gl.num_binary_formats <= 0 || !g_gl.ProgramBinary ||
        !g_gl.GetProgramiv || !g_gl.DeleteProgram) {
        return 0;
    }
    if (!bin || bin_len == 0 || bin_len > (size_t)INT32_MAX) return 0;
    GLuint prog = g_gl.CreateProgram();
    if (!prog) return 0;
    msys_drain_errors();
    g_gl.ProgramBinary(prog, (GLenum)fmt, bin, (GLsizei)bin_len);
    GLint ok = 0;
    g_gl.GetProgramiv(prog, GL_LINK_STATUS, &ok);
    if ((g_gl.GetError && g_gl.GetError() != GL_NO_ERROR) || !ok) {
        g_gl.DeleteProgram(prog);
        return 0;
    }
    return prog;
}

void msys_gl_delete_program(uint32_t prog) {
    if (!g_gl.ready || prog == 0u || !g_gl.DeleteProgram) return;
    if ((g_gl_cache.valid_mask & MSYS_GLC_PROGRAM) != 0u &&
        g_gl_cache.program == (GLuint)prog) {
        g_gl_cache.valid_mask &= ~MSYS_GLC_PROGRAM;
        g_gl_cache.invalidations++;
    }
    g_gl.DeleteProgram(prog);
}

void msys_gl_use_program(uint32_t prog) {
    msys_cache_use_program((GLuint)prog);
}

void msys_gl_bind_ubo_block(uint32_t prog, const uint8_t *name, size_t name_len, uint32_t binding) {
    if (!g_gl.ready || prog == 0 || !g_gl.GetUniformBlockIndex || !g_gl.UniformBlockBinding) return;
    char buf[256];
    msys_copy_cstr(buf, sizeof(buf), name, name_len);
    if (buf[0] == '\0') return;
    GLuint idx = g_gl.GetUniformBlockIndex(prog, buf);
    if (idx != GL_INVALID_INDEX) {
        g_gl.UniformBlockBinding(prog, idx, binding);
    }
}

static GLint msys_uniform_loc(uint32_t prog, const uint8_t *name, size_t name_len) {
    if (!g_gl.ready || prog == 0 || !g_gl.GetUniformLocation) return -1;
    char buf[256];
    msys_copy_cstr(buf, sizeof(buf), name, name_len);
    if (buf[0] == '\0') return -1;
    return g_gl.GetUniformLocation(prog, buf);
}

void msys_gl_uniform1i(uint32_t prog, const uint8_t *name, size_t name_len, int32_t val) {
    GLint loc = msys_uniform_loc(prog, name, name_len);
    if (loc < 0) return;
    if (g_gl.ProgramUniform1i) {
        g_gl.ProgramUniform1i(prog, loc, val);
    } else if (g_gl.Uniform1i) {
        GLuint prev_u = msys_cache_current_program();
        if (prev_u != (GLuint)prog) msys_cache_use_program((GLuint)prog);
        g_gl.Uniform1i(loc, val);
        if (prev_u != (GLuint)prog) msys_cache_use_program(prev_u);
    }
}

void msys_gl_uniform4f(
    uint32_t prog, const uint8_t *name, size_t name_len,
    float x, float y, float z, float w
) {
    GLint loc = msys_uniform_loc(prog, name, name_len);
    if (loc < 0) return;
    if (g_gl.ProgramUniform4f) {
        g_gl.ProgramUniform4f(prog, loc, x, y, z, w);
    } else if (g_gl.Uniform4f) {
        GLuint prev_u = msys_cache_current_program();
        if (prev_u != (GLuint)prog) msys_cache_use_program((GLuint)prog);
        g_gl.Uniform4f(loc, x, y, z, w);
        if (prev_u != (GLuint)prog) msys_cache_use_program(prev_u);
    }
}

void msys_gl_uniform_mat4(
    uint32_t prog, const uint8_t *name, size_t name_len,
    bool transpose, const float *vals, size_t vals_len
) {
    if (!vals || vals_len < 16) return;
    GLint loc = msys_uniform_loc(prog, name, name_len);
    if (loc < 0) return;
    GLboolean tr = transpose ? GL_TRUE : GL_FALSE;
    if (g_gl.ProgramUniformMatrix4fv) {
        g_gl.ProgramUniformMatrix4fv(prog, loc, 1, tr, vals);
    } else if (g_gl.UniformMatrix4fv) {
        GLuint prev_u = msys_cache_current_program();
        if (prev_u != (GLuint)prog) msys_cache_use_program((GLuint)prog);
        g_gl.UniformMatrix4fv(loc, 1, tr, vals);
        if (prev_u != (GLuint)prog) msys_cache_use_program(prev_u);
    }
}

static int msys_copy_exact_cstr(char *dst, size_t dst_cap, const uint8_t *src, size_t src_len) {
    if (!dst || dst_cap == 0u || !src || src_len == 0u) return 0;
    size_t n = 0u;
    while (n < src_len && src[n] != 0u) {
        if (n >= dst_cap - 1u) return 0;
        dst[n] = (char)src[n];
        n++;
    }
    if (n == 0u) return 0;
    dst[n] = '\0';
    return 1;
}

int32_t msys_gl_query_uniform_loc(uint32_t prog, const uint8_t *name, size_t name_len) {
    if (!g_gl.ready || prog == 0u || !g_gl.GetUniformLocation) return -1;
    char buf[256];
    if (!msys_copy_exact_cstr(buf, sizeof(buf), name, name_len)) return -1;
    GLint loc = g_gl.GetUniformLocation((GLuint)prog, buf);
    return loc >= 0 ? (int32_t)loc : -1;
}

int32_t msys_gl_query_ubo_index(uint32_t prog, const uint8_t *name, size_t name_len) {
    if (!g_gl.ready || prog == 0u || !g_gl.GetUniformBlockIndex) return -1;
    char buf[256];
    if (!msys_copy_exact_cstr(buf, sizeof(buf), name, name_len)) return -1;
    GLuint idx = g_gl.GetUniformBlockIndex((GLuint)prog, buf);
    if (idx == GL_INVALID_INDEX || idx > (GLuint)INT32_MAX) return -1;
    return (int32_t)idx;
}

/* Converts a Blood slice scalar element count into a GL vector/matrix count.
 * Rejects zero, partial trailing components, and values exceeding GLsizei or PTRDIFF_MAX bytes. */
static GLsizei msys_uniform_elem_count(size_t count, size_t comps, size_t elem_size) {
    if (comps == 0u || elem_size == 0u || count == 0u) return 0;
    if ((count % comps) != 0u) return 0;
    if (count > (size_t)PTRDIFF_MAX / elem_size) return 0;
    size_t n = count / comps;
    if (n > (size_t)INT32_MAX) return 0;
    return (GLsizei)n;
}

void msys_gl_uniform_1iv(int32_t loc, const int32_t *vals, size_t count) {
    if (!g_gl.ready || loc < 0 || !vals || !g_gl.Uniform1iv) return;
    GLsizei n = msys_uniform_elem_count(count, 1u, sizeof(int32_t));
    if (n <= 0) return;
    g_gl.Uniform1iv((GLint)loc, n, (const GLint *)vals);
}

void msys_gl_uniform_2iv(int32_t loc, const int32_t *vals, size_t count) {
    if (!g_gl.ready || loc < 0 || !vals || !g_gl.Uniform2iv) return;
    GLsizei n = msys_uniform_elem_count(count, 2u, sizeof(int32_t));
    if (n <= 0) return;
    g_gl.Uniform2iv((GLint)loc, n, (const GLint *)vals);
}

void msys_gl_uniform_1fv(int32_t loc, const float *vals, size_t count) {
    if (!g_gl.ready || loc < 0 || !vals || !g_gl.Uniform1fv) return;
    GLsizei n = msys_uniform_elem_count(count, 1u, sizeof(float));
    if (n <= 0) return;
    g_gl.Uniform1fv((GLint)loc, n, vals);
}

void msys_gl_uniform_2fv(int32_t loc, const float *vals, size_t count) {
    if (!g_gl.ready || loc < 0 || !vals || !g_gl.Uniform2fv) return;
    GLsizei n = msys_uniform_elem_count(count, 2u, sizeof(float));
    if (n <= 0) return;
    g_gl.Uniform2fv((GLint)loc, n, vals);
}

void msys_gl_uniform_3fv(int32_t loc, const float *vals, size_t count) {
    if (!g_gl.ready || loc < 0 || !vals || !g_gl.Uniform3fv) return;
    GLsizei n = msys_uniform_elem_count(count, 3u, sizeof(float));
    if (n <= 0) return;
    g_gl.Uniform3fv((GLint)loc, n, vals);
}

void msys_gl_uniform_4fv(int32_t loc, const float *vals, size_t count) {
    if (!g_gl.ready || loc < 0 || !vals || !g_gl.Uniform4fv) return;
    GLsizei n = msys_uniform_elem_count(count, 4u, sizeof(float));
    if (n <= 0) return;
    g_gl.Uniform4fv((GLint)loc, n, vals);
}

void msys_gl_uniform_mat4fv(int32_t loc, const float *vals, size_t count) {
    if (!g_gl.ready || loc < 0 || !vals || !g_gl.UniformMatrix4fv) return;
    GLsizei n = msys_uniform_elem_count(count, 16u, sizeof(float));
    if (n <= 0) return;
    g_gl.UniformMatrix4fv((GLint)loc, n, GL_FALSE, vals);
}

void msys_gl_delete_buffer(uint32_t buf);

uint32_t msys_gl_create_buffer(uint64_t size, uint32_t usage) {
    if (!g_gl.ready || size == 0u || size > (uint64_t)PTRDIFF_MAX) return 0;
    if (!g_gl.BindBuffer || !g_gl.BufferData) return 0;
    GLuint buf = 0;
    g_gl.GenBuffers(1, &buf);
    if (!buf) return 0;
    GLenum gl_usage = usage ? (GLenum)usage : GL_DYNAMIC_DRAW;
    GLuint prev = msys_cache_peek_u32(
        MSYS_GLC_ARRAY_BUF, GL_ARRAY_BUFFER_BINDING, &g_gl_cache.array_buf
    );
    if (prev == buf) {
        prev = 0u;
        if (g_host_gl_shadow != NULL && g_host_gl_shadow->magic == MSYS_HOST_GL_SHADOW_MAGIC &&
            g_host_gl_shadow->array_buf == buf) {
            g_host_gl_shadow->array_buf = 0u;
        }
    }
    msys_drain_errors();
    g_gl.BindBuffer(GL_ARRAY_BUFFER, buf);
    g_gl.BufferData(GL_ARRAY_BUFFER, (GLsizeiptr)size, NULL, gl_usage);
    GLenum alloc_err = msys_gl_take_error();
    g_gl.BindBuffer(GL_ARRAY_BUFFER, prev);
    if (alloc_err != GL_NO_ERROR) {
        msys_gl_delete_buffer(buf);
        msys_drain_errors();
        return 0;
    }
    if (gl_usage == GL_STREAM_DRAW || gl_usage == GL_DYNAMIC_DRAW) {
        msys_stream_buf_track(buf, (GLsizeiptr)size);
    } else {
        msys_stream_buf_untrack(buf);
    }
    return buf;
}

void msys_gl_delete_buffer(uint32_t buf) {
    if (!g_gl.ready || buf == 0u || !g_gl.DeleteBuffers) return;
    msys_stream_buf_untrack((GLuint)buf);
    msys_owned_vao_clear_ebo((GLuint)buf);
    if (g_host_gl_shadow != NULL && g_host_gl_shadow->magic == MSYS_HOST_GL_SHADOW_MAGIC) {
        if (g_host_gl_shadow->array_buf == buf) {
            g_host_gl_shadow->array_buf = 0u;
        }
        if (g_host_gl_shadow->element_buf == buf) {
            g_host_gl_shadow->element_buf = 0u;
        }
    }
    uint32_t cleared = 0u;
    if ((g_gl_cache.valid_mask & MSYS_GLC_ARRAY_BUF) != 0u &&
        g_gl_cache.array_buf == (GLuint)buf) {
        g_gl_cache.valid_mask &= ~MSYS_GLC_ARRAY_BUF;
        cleared = 1u;
    }
    if ((g_gl_cache.valid_mask & MSYS_GLC_ELEMENT_BUF) != 0u &&
        g_gl_cache.element_buf == (GLuint)buf) {
        g_gl_cache.valid_mask &= ~MSYS_GLC_ELEMENT_BUF;
        cleared = 1u;
    }
    if ((g_gl_cache.valid_mask & MSYS_GLC_UBO_GENERIC) != 0u &&
        g_gl_cache.ubo_generic == (GLuint)buf) {
        g_gl_cache.valid_mask &= ~MSYS_GLC_UBO_GENERIC;
        cleared = 1u;
    }
    if ((g_gl_cache.valid_mask & MSYS_GLC_UNPACK_BUF) != 0ull &&
        g_gl_cache.unpack_buf == (GLuint)buf) {
        g_gl_cache.valid_mask &= ~MSYS_GLC_UNPACK_BUF;
        cleared = 1u;
    }
    if ((g_gl_cache.valid_mask & MSYS_GLC_DRAW_INDIRECT_BUF) != 0ull &&
        g_gl_cache.draw_indirect_buf == (GLuint)buf) {
        g_gl_cache.valid_mask &= ~MSYS_GLC_DRAW_INDIRECT_BUF;
        cleared = 1u;
    }
    if ((g_gl_cache.valid_mask & MSYS_GLC_COPY_READ_BUF) != 0ull &&
        g_gl_cache.copy_read_buf == (GLuint)buf) {
        g_gl_cache.valid_mask &= ~MSYS_GLC_COPY_READ_BUF;
        cleared = 1u;
    }
    if ((g_gl_cache.valid_mask & MSYS_GLC_COPY_WRITE_BUF) != 0ull &&
        g_gl_cache.copy_write_buf == (GLuint)buf) {
        g_gl_cache.valid_mask &= ~MSYS_GLC_COPY_WRITE_BUF;
        cleared = 1u;
    }
    for (uint32_t u = 0u; u < (uint32_t)MSYS_GL_UBO_SLOTS; u++) {
        uint16_t ubit = (uint16_t)(1u << u);
        if ((g_gl_cache.ubo_valid_mask & ubit) != 0u &&
            g_gl_cache.ubo_buf[u] == (GLuint)buf) {
            g_gl_cache.ubo_valid_mask = (uint16_t)(g_gl_cache.ubo_valid_mask & (uint16_t)~ubit);
            cleared = 1u;
        }
    }
    if (cleared != 0u) {
        g_gl_cache.invalidations++;
    }
    g_gl.DeleteBuffers(1, &buf);
}

static GLsizeiptr msys_query_bound_buffer_size(GLenum target) {
    if (g_gl.GetBufferParameteri64v) {
        GLint64 sz64 = 0;
        g_gl.GetBufferParameteri64v(target, GL_BUFFER_SIZE, &sz64);
        if (sz64 > 0 && (uint64_t)sz64 <= (uint64_t)PTRDIFF_MAX) {
            return (GLsizeiptr)sz64;
        }
        return 0;
    }
    if (g_gl.GetBufferParameteriv) {
        GLint sz32 = 0;
        g_gl.GetBufferParameteriv(target, GL_BUFFER_SIZE, &sz32);
        if (sz32 > 0) {
            return (GLsizeiptr)sz32;
        }
    }
    return 0;
}

static size_t msys_next_stream_cap(size_t needed) {
    size_t limit = MSYS_GL_STREAM_GROW_MAX;
    if (limit > (size_t)PTRDIFF_MAX) limit = (size_t)PTRDIFF_MAX;
    if (needed >= limit) return needed;
    size_t cap = 1u;
    while (cap < needed && cap <= (limit >> 1)) {
        cap <<= 1;
    }
    return cap < needed ? limit : cap;
}

static void msys_upload_stream_buffer(
    GLenum target, GLuint buf, const uint8_t *data, size_t data_len
) {
    if (!data || data_len == 0u || data_len > (size_t)PTRDIFF_MAX || !g_gl.BufferData) return;
    GLsizeiptr stream_cap = msys_stream_buf_size(buf);
    int was_tracked = stream_cap > 0 ? 1 : 0;
    if (!was_tracked) {
        // Query the bound buffer size on a tracking miss (for example after OOM
        // when growing the tracking table or for externally created buffers) so
        // a small draw never shrinks an existing larger allocation.
        stream_cap = msys_query_bound_buffer_size(target);
    }
    if (stream_cap > 0 && (uint64_t)data_len <= (uint64_t)stream_cap &&
        g_gl.BufferSubData) {
        // Orphan GL_STREAM_DRAW storage at its capacity before writing from
        // offset 0 so the driver allocates fresh backing instead of stalling on
        // an in-flight draw, without shrinking the VBO.
        g_gl.BufferData(target, stream_cap, NULL, GL_STREAM_DRAW);
        g_gl.BufferSubData(target, 0, (GLsizeiptr)data_len, data);
        if (!was_tracked) {
            msys_stream_buf_track(buf, stream_cap);
        }
        return;
    }
    if (g_gl.BufferSubData) {
        size_t new_cap = msys_next_stream_cap(data_len);
        if (new_cap > data_len) {
            g_gl.BufferData(target, (GLsizeiptr)new_cap, NULL, GL_STREAM_DRAW);
            g_gl.BufferSubData(target, 0, (GLsizeiptr)data_len, data);
            msys_stream_buf_track(buf, (GLsizeiptr)new_cap);
            return;
        }
    }
    g_gl.BufferData(target, (GLsizeiptr)data_len, data, GL_STREAM_DRAW);
    msys_stream_buf_track(buf, (GLsizeiptr)data_len);
}

void msys_gl_update_buffer(
    uint32_t buf, uint32_t target, uint64_t off,
    const uint8_t *data, size_t data_len
) {
    if (!g_gl.ready || buf == 0 || !data || data_len == 0) return;
    if (!g_gl.BindBuffer || !g_gl.BufferSubData) return;
    if (off > (uint64_t)PTRDIFF_MAX || data_len > (size_t)PTRDIFF_MAX ||
        off > (uint64_t)PTRDIFF_MAX - (uint64_t)data_len) {
        return;
    }
    GLenum t = target ? (GLenum)target : GL_ARRAY_BUFFER;
    msys_cache_bind_buffer(t, (GLuint)buf);
    if (off == 0u && g_gl.BufferData) {
        GLsizeiptr stream_cap = msys_stream_buf_size((GLuint)buf);
        if (t == GL_DRAW_INDIRECT_BUFFER && stream_cap > 0 && (uint64_t)data_len <= (uint64_t)stream_cap) {
            // Orphan in-flight MDI command buffer in one driver call to avoid GPU pipeline stalls.
            g_gl.BufferData(GL_DRAW_INDIRECT_BUFFER, (GLsizeiptr)data_len, data, GL_STREAM_DRAW);
            return;
        }
        if (stream_cap > 0 && (uint64_t)data_len == (uint64_t)stream_cap) {
            // Full-buffer overwrite: orphan and upload in a single async driver command.
            g_gl.BufferData(t, (GLsizeiptr)data_len, data, GL_STREAM_DRAW);
            return;
        }
    }
    g_gl.BufferSubData(t, (GLintptr)off, (GLsizeiptr)data_len, data);
}

void msys_gl_bind_ubo_base(uint32_t binding, uint32_t buf, uint64_t off, uint64_t size) {
    if (!g_gl.ready) return;
    int active = msys_cache_active();
    uint16_t ubit = binding < (uint32_t)MSYS_GL_UBO_SLOTS ? (uint16_t)(1u << binding) : 0u;
    if (size > 0u && buf != 0u && g_gl.BindBufferRange) {
        if (off > (uint64_t)PTRDIFF_MAX || size > (uint64_t)PTRDIFF_MAX ||
            off > (uint64_t)PTRDIFF_MAX - size) {
            return;
        }
        int ubo_track = active || g_gl_cache.host_exclusives_seeded != 0u;
        if (ubo_track && ubit != 0u && (g_gl_cache.ubo_valid_mask & ubit) != 0u &&
            g_gl_cache.ubo_buf[binding] == (GLuint)buf &&
            g_gl_cache.ubo_start[binding] == (GLint64)off &&
            g_gl_cache.ubo_size[binding] == (GLint64)size) {
            g_gl_cache.calls_saved++;
            return;
        }
        if (g_state_depth > 0) {
            msys_state_save_slot(MSYS_GLS_UBO_GENERIC);
            msys_state_save_ubo_slot(binding);
            msys_state_mark_dirty(MSYS_GLS_UBO_GENERIC);
            if (g_state_overflow == 0 && ubit != 0u) {
                MsysGlState *st = msys_state_at(g_state_depth - 1);
                st->ubo_dirty_mask = (uint16_t)(st->ubo_dirty_mask | ubit);
            }
        }
        g_gl.BindBufferRange(GL_UNIFORM_BUFFER, binding, buf, (GLintptr)off, (GLsizeiptr)size);
        g_gl_cache.calls_issued++;
        if (ubo_track) {
            g_gl_cache.ubo_generic = (GLuint)buf;
            g_gl_cache.valid_mask |= MSYS_GLC_UBO_GENERIC;
        }
        if (ubit != 0u && (ubo_track || binding >= 6u)) {
            g_gl_cache.ubo_buf[binding] = (GLuint)buf;
            g_gl_cache.ubo_start[binding] = (GLint64)off;
            g_gl_cache.ubo_size[binding] = (GLint64)size;
            g_gl_cache.ubo_valid_mask = (uint16_t)(g_gl_cache.ubo_valid_mask | ubit);
        }
    } else if (g_gl.BindBufferBase) {
        int ubo_track = active || g_gl_cache.host_exclusives_seeded != 0u;
        if (ubo_track && ubit != 0u && (g_gl_cache.ubo_valid_mask & ubit) != 0u &&
            g_gl_cache.ubo_buf[binding] == (GLuint)buf &&
            g_gl_cache.ubo_start[binding] == 0 &&
            g_gl_cache.ubo_size[binding] == 0) {
            g_gl_cache.calls_saved++;
            return;
        }
        if (g_state_depth > 0) {
            msys_state_save_slot(MSYS_GLS_UBO_GENERIC);
            msys_state_save_ubo_slot(binding);
            msys_state_mark_dirty(MSYS_GLS_UBO_GENERIC);
            if (g_state_overflow == 0 && ubit != 0u) {
                MsysGlState *st = msys_state_at(g_state_depth - 1);
                st->ubo_dirty_mask = (uint16_t)(st->ubo_dirty_mask | ubit);
            }
        }
        g_gl.BindBufferBase(GL_UNIFORM_BUFFER, binding, buf);
        g_gl_cache.calls_issued++;
        if (ubo_track) {
            g_gl_cache.ubo_generic = (GLuint)buf;
            g_gl_cache.valid_mask |= MSYS_GLC_UBO_GENERIC;
        }
        if (ubit != 0u && (ubo_track || binding >= 6u)) {
            g_gl_cache.ubo_buf[binding] = (GLuint)buf;
            g_gl_cache.ubo_start[binding] = 0;
            g_gl_cache.ubo_size[binding] = 0;
            g_gl_cache.ubo_valid_mask = (uint16_t)(g_gl_cache.ubo_valid_mask | ubit);
        }
    }
}

uint32_t msys_gl_create_tex2d(
    int32_t w, int32_t h, uint32_t internal_fmt,
    uint32_t fmt, uint32_t ty, int32_t filter, int32_t wrap
) {
    if (!g_gl.ready || w <= 0 || h <= 0) return 0;
    if (!g_gl.GenTextures || !g_gl.BindTexture || !g_gl.TexParameteri || !g_gl.TexImage2D) return 0;
    GLuint tex = 0;
    g_gl.GenTextures(1, &tex);
    if (!tex) return 0;

    GLint prev_tex = 0;
    g_gl.GetIntegerv(GL_TEXTURE_BINDING_2D, &prev_tex);
    MsysUnpackState up;
    msys_unpack_save_reset(&up);

    g_gl.BindTexture(GL_TEXTURE_2D, tex);
    GLint min_f = filter ? filter : GL_LINEAR;
    GLint mag_f = (min_f == GL_NEAREST || min_f == GL_NEAREST_MIPMAP_NEAREST || min_f == GL_NEAREST_MIPMAP_LINEAR)
        ? GL_NEAREST : GL_LINEAR;
    int is_mip = (min_f == GL_NEAREST_MIPMAP_NEAREST || min_f == GL_LINEAR_MIPMAP_NEAREST ||
                  min_f == GL_NEAREST_MIPMAP_LINEAR || min_f == GL_LINEAR_MIPMAP_LINEAR);
    g_gl.TexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, min_f);
    g_gl.TexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, mag_f);
    if (wrap) {
        g_gl.TexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, wrap);
        g_gl.TexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, wrap);
    }
    if (!is_mip) {
        g_gl.TexParameteri(GL_TEXTURE_2D, GL_TEXTURE_BASE_LEVEL, 0);
        g_gl.TexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 0);
    }
    g_gl.TexImage2D(GL_TEXTURE_2D, 0, (GLint)internal_fmt, w, h, 0, (GLenum)fmt, (GLenum)ty, NULL);

    msys_unpack_restore(&up);
    g_gl.BindTexture(GL_TEXTURE_2D, msys_u32_id(prev_tex));
    return tex;
}

void msys_gl_delete_tex2d(uint32_t tex) {
    if (!g_gl.ready || tex == 0u || !g_gl.DeleteTextures) return;
    uint32_t cleared = 0u;
    for (uint32_t u = 0u; u < (uint32_t)MSYS_GL_TEX_UNITS; u++) {
        uint32_t bit = 1u << u;
        if ((g_gl_cache.tex2d_valid_mask & bit) != 0u &&
            g_gl_cache.tex2d[u] == (GLuint)tex) {
            g_gl_cache.tex2d_valid_mask &= ~bit;
            cleared = 1u;
        }
        if ((g_gl_cache.tex2d_array_valid_mask & bit) != 0u &&
            g_gl_cache.tex2d_array[u] == (GLuint)tex) {
            g_gl_cache.tex2d_array_valid_mask &= ~bit;
            cleared = 1u;
        }
    }
    {
        MsysMipTexEntry *me = &g_mip_tex_cache[tex & (MSYS_MIP_TEX_CACHE_SLOTS - 1u)];
        if (me->tex == (GLuint)tex) {
            me->tex = 0u;
            me->ready = 0u;
        }
    }
    if (g_host_gl_shadow != NULL && g_host_gl_shadow->magic == MSYS_HOST_GL_SHADOW_MAGIC) {
        uint32_t cm = g_host_gl_shadow->c_tex2d_mask;
        if (cm != 0u) {
            for (uint32_t u = 0u; u < 12u; u++) {
                uint32_t bit = 1u << u;
                if ((cm & bit) != 0u && g_host_gl_shadow->c_tex2d[u] == tex) {
                    cm &= ~bit;
                }
            }
            g_host_gl_shadow->c_tex2d_mask = cm;
        }
    }
    if (cleared != 0u) {
        g_gl_cache.invalidations++;
    }
    g_gl.DeleteTextures(1, &tex);
}

uint32_t msys_gl_create_depth_tex2d(int32_t w, int32_t h, uint32_t internal_fmt, int32_t linear) {
    if (!g_gl.ready || w <= 0 || h <= 0) return 0u;
    GLenum fmt = 0u;
    GLenum ty = 0u;
    switch (internal_fmt) {
        case GL_DEPTH_COMPONENT24:
            fmt = GL_DEPTH_COMPONENT;
            ty = GL_UNSIGNED_INT;
            break;
        case GL_DEPTH_COMPONENT32F:
            fmt = GL_DEPTH_COMPONENT;
            ty = GL_FLOAT;
            break;
        case GL_DEPTH24_STENCIL8:
            fmt = GL_DEPTH_STENCIL;
            ty = GL_UNSIGNED_INT_24_8;
            break;
        default:
            return 0u;
    }
    if (!g_gl.GetError || !g_gl.GetIntegerv || !g_gl.BindBuffer ||
        !g_gl.GenTextures || !g_gl.DeleteTextures || !g_gl.BindTexture ||
        !g_gl.TexParameteri || !g_gl.TexParameterfv || !g_gl.TexImage2D) {
        return 0u;
    }
    MsysUnpackState up;
    if (!msys_unpack_save_reset_checked(&up)) {
        return 0u;
    }
    GLuint tex = 0u;
    g_gl.GenTextures(1, &tex);
    if (tex == 0u || msys_gl_take_error() != GL_NO_ERROR) {
        if (tex != 0u) msys_gl_delete_tex2d((uint32_t)tex);
        msys_unpack_restore(&up);
        return 0u;
    }

    GLuint prev_tex = msys_cache_peek_active_tex2d();
    if (msys_gl_take_error() != GL_NO_ERROR) {
        msys_gl_delete_tex2d((uint32_t)tex);
        msys_unpack_restore(&up);
        return 0u;
    }
    int tex_changed = 0;
    GLenum err = GL_NO_ERROR;

    if (tex != prev_tex) {
        g_gl.BindTexture(GL_TEXTURE_2D, tex);
        tex_changed = 1;
        err = msys_gl_take_error();
    }
    if (err == GL_NO_ERROR) {
        static const GLfloat border[4] = { 1.0f, 1.0f, 1.0f, 1.0f };
        GLint filt = (linear != 0) ? GL_LINEAR : GL_NEAREST;
        g_gl.TexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, filt);
        g_gl.TexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, filt);
        g_gl.TexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_BORDER);
        g_gl.TexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_BORDER);
        g_gl.TexParameterfv(GL_TEXTURE_2D, GL_TEXTURE_BORDER_COLOR, border);
        g_gl.TexParameteri(GL_TEXTURE_2D, GL_TEXTURE_COMPARE_MODE, GL_NONE);
        g_gl.TexParameteri(GL_TEXTURE_2D, GL_TEXTURE_BASE_LEVEL, 0);
        g_gl.TexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 0);
        g_gl.TexImage2D(
            GL_TEXTURE_2D, 0, (GLint)internal_fmt,
            (GLsizei)w, (GLsizei)h, 0,
            fmt, ty, NULL
        );
        err = msys_gl_take_error();
    }

    msys_unpack_restore(&up);
    if (tex_changed) {
        g_gl.BindTexture(GL_TEXTURE_2D, prev_tex);
    }
    if (err != GL_NO_ERROR) {
        msys_gl_delete_tex2d((uint32_t)tex);
        return 0u;
    }
    return (uint32_t)tex;
}

static int msys_gl_bound_tex2d_is_integer(void) {
    if (g_gl.gl_major < 3) {
        return 0;
    }
    if (!g_gl.GetTexLevelParameteriv) {
        return 1;
    }
    GLint red_type = GL_NONE;
    g_gl.GetTexLevelParameteriv(GL_TEXTURE_2D, 0, GL_TEXTURE_RED_TYPE, &red_type);
    if (msys_gl_take_error() != GL_NO_ERROR) {
        return 1;
    }
    return (red_type == (GLint)GL_INT || red_type == (GLint)GL_UNSIGNED_INT) ? 1 : 0;
}

int32_t msys_gl_generate_mipmap_2d(uint32_t tex) {
    if (!g_gl.ready || tex == 0u || !g_gl.GetError || !g_gl.BindTexture || !g_gl.GenerateMipmap) {
        return -1;
    }
    MsysMipTexEntry *me = &g_mip_tex_cache[tex & (MSYS_MIP_TEX_CACHE_SLOTS - 1u)];
    if (me->tex == (GLuint)tex && me->ready != 0u) {
        if (g_gl.GenerateTextureMipmap != NULL) {
            g_gl.GenerateTextureMipmap((GLuint)tex);
            return 0;
        }
        GLuint prev_fast = msys_cache_peek_active_tex2d();
        if ((GLuint)tex != prev_fast) {
            g_gl.BindTexture(GL_TEXTURE_2D, (GLuint)tex);
        }
        g_gl.GenerateMipmap(GL_TEXTURE_2D);
        if ((GLuint)tex != prev_fast) {
            g_gl.BindTexture(GL_TEXTURE_2D, prev_fast);
        }
        return 0;
    }

    GLuint prev_tex = msys_cache_peek_active_tex2d();
    int tex_changed = 0;
    GLenum err = GL_NO_ERROR;

    msys_drain_errors();
    if ((GLuint)tex != prev_tex) {
        g_gl.BindTexture(GL_TEXTURE_2D, (GLuint)tex);
        tex_changed = 1;
        err = msys_gl_take_error();
    }
    if (err == GL_NO_ERROR && g_gl.TexParameteri) {
        g_gl.TexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAX_LEVEL, 1000);
        err = msys_gl_take_error();
        if (err == GL_NO_ERROR && !msys_gl_bound_tex2d_is_integer()) {
            g_gl.TexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR_MIPMAP_LINEAR);
            err = msys_gl_take_error();
        }
    }
    if (err == GL_NO_ERROR) {
        g_gl.GenerateMipmap(GL_TEXTURE_2D);
        err = msys_gl_take_error();
    }
    if (tex_changed) {
        g_gl.BindTexture(GL_TEXTURE_2D, prev_tex);
    }
    if (err == GL_NO_ERROR) {
        me->tex = (GLuint)tex;
        me->ready = 1u;
        return 0;
    }
    return -1;
}

void msys_gl_upload_tex2d(
    uint32_t tex, int32_t w, int32_t h, uint32_t fmt, uint32_t ty,
    const uint8_t *pixels, size_t pixels_len
) {
    if (!g_gl.ready || tex == 0 || w <= 0 || h <= 0 || !pixels || pixels_len == 0) return;
    if (!g_gl.BindTexture || !g_gl.TexSubImage2D) return;
    uint64_t bpp = msys_tex_bytes_per_pixel((GLenum)fmt, (GLenum)ty);
    if (bpp > 0u) {
        uint64_t uw = (uint64_t)w;
        uint64_t uh = (uint64_t)h;
        if (uw > UINT64_MAX / bpp) return;
        uint64_t row = uw * bpp;
        if (uh > UINT64_MAX / row || row * uh > (uint64_t)pixels_len) return;
    } else if ((uint64_t)w * (uint64_t)h > (uint64_t)pixels_len) {
        return;
    }
    GLint prev_tex = 0;
    g_gl.GetIntegerv(GL_TEXTURE_BINDING_2D, &prev_tex);
    MsysUnpackState up;
    msys_unpack_save_reset(&up);

    g_gl.BindTexture(GL_TEXTURE_2D, tex);
    g_gl.TexSubImage2D(GL_TEXTURE_2D, 0, 0, 0, w, h, (GLenum)fmt, (GLenum)ty, pixels);

    msys_unpack_restore(&up);
    g_gl.BindTexture(GL_TEXTURE_2D, msys_u32_id(prev_tex));
}

void msys_gl_upload_sub_tex2d(
    uint32_t tex, int32_t x, int32_t y, int32_t w, int32_t h,
    const uint8_t *rgba, size_t rgba_len
) {
    if (!g_gl.ready || tex == 0 || x < 0 || y < 0 || w <= 0 || h <= 0 || !rgba) return;
    if (x > INT32_MAX - w || y > INT32_MAX - h) return;
    if (!g_gl.BindTexture || !g_gl.TexSubImage2D) return;
    uint64_t need = (uint64_t)w * (uint64_t)h * 4u;
    if (need > (uint64_t)rgba_len) return;

    GLint prev_tex = 0;
    g_gl.GetIntegerv(GL_TEXTURE_BINDING_2D, &prev_tex);
    MsysUnpackState up;
    msys_unpack_save_reset(&up);

    g_gl.BindTexture(GL_TEXTURE_2D, tex);
    g_gl.TexSubImage2D(GL_TEXTURE_2D, 0, x, y, w, h, GL_RGBA, GL_UNSIGNED_BYTE, rgba);

    msys_unpack_restore(&up);
    g_gl.BindTexture(GL_TEXTURE_2D, msys_u32_id(prev_tex));
}

uint32_t msys_gl_create_tex2d_array(int32_t w, int32_t h, int32_t layers, int32_t nearest) {
    if (!g_gl.ready || w <= 0 || h <= 0 || layers <= 0) return 0u;
    if (!g_gl.GenTextures || !g_gl.BindTexture || !g_gl.TexParameteri ||
        !g_gl.TexImage3D || !g_gl.DeleteTextures) {
        return 0u;
    }
    GLuint tex = 0u;
    g_gl.GenTextures(1, &tex);
    if (tex == 0u) return 0u;

    GLint prev_tex = 0;
    if (g_gl.GetIntegerv) {
        g_gl.GetIntegerv(GL_TEXTURE_BINDING_2D_ARRAY, &prev_tex);
    }
    MsysUnpackState up;
    msys_unpack_save_reset(&up);

    msys_drain_errors();
    g_gl.BindTexture(GL_TEXTURE_2D_ARRAY, tex);
    GLint filt = nearest != 0 ? GL_NEAREST : GL_LINEAR;
    g_gl.TexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MIN_FILTER, filt);
    g_gl.TexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MAG_FILTER, filt);
    g_gl.TexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    g_gl.TexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
    g_gl.TexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_BASE_LEVEL, 0);
    g_gl.TexParameteri(GL_TEXTURE_2D_ARRAY, GL_TEXTURE_MAX_LEVEL, 0);
    g_gl.TexImage3D(
        GL_TEXTURE_2D_ARRAY, 0, (GLint)GL_RGBA8,
        (GLsizei)w, (GLsizei)h, (GLsizei)layers, 0,
        GL_RGBA, GL_UNSIGNED_BYTE, NULL
    );
    GLenum err = g_gl.GetError ? g_gl.GetError() : GL_NO_ERROR;

    msys_unpack_restore(&up);
    g_gl.BindTexture(GL_TEXTURE_2D_ARRAY, msys_u32_id(prev_tex));
    if (err != GL_NO_ERROR) {
        g_gl.DeleteTextures(1, &tex);
        return 0u;
    }
    return tex;
}

int32_t msys_gl_upload_tex2d_array_layer(
    uint32_t tex, int32_t layer,
    int32_t x, int32_t y, int32_t w, int32_t h,
    const uint8_t *rgba, size_t rgba_len
) {
    if (!g_gl.ready || tex == 0u || layer < 0 || x < 0 || y < 0 || w <= 0 || h <= 0 || !rgba) {
        return -1;
    }
    if (x > INT32_MAX - w || y > INT32_MAX - h) return -1;
    if (!g_gl.BindTexture || !g_gl.TexSubImage3D) return -1;
    uint64_t need = (uint64_t)w * (uint64_t)h * 4u;
    if (need > (uint64_t)rgba_len) return -1;

    GLint prev_tex = 0;
    if (g_gl.GetIntegerv) {
        g_gl.GetIntegerv(GL_TEXTURE_BINDING_2D_ARRAY, &prev_tex);
    }
    MsysUnpackState up;
    msys_unpack_save_reset(&up);

    g_gl.BindTexture(GL_TEXTURE_2D_ARRAY, (GLuint)tex);
    g_gl.TexSubImage3D(
        GL_TEXTURE_2D_ARRAY, 0,
        (GLint)x, (GLint)y, (GLint)layer,
        (GLsizei)w, (GLsizei)h, 1,
        GL_RGBA, GL_UNSIGNED_BYTE, rgba
    );

    msys_unpack_restore(&up);
    g_gl.BindTexture(GL_TEXTURE_2D_ARRAY, msys_u32_id(prev_tex));
    return 0;
}

int32_t msys_gl_copy_fbo_to_tex2d_array_layer(
    uint32_t src_fbo, int32_t sx, int32_t sy,
    uint32_t dst_tex_array, int32_t layer,
    int32_t dx, int32_t dy, int32_t w, int32_t h
) {
    if (!g_gl.ready || dst_tex_array == 0u) return -1;
    if (sx < 0 || sy < 0 || layer < 0 || dx < 0 || dy < 0 || w <= 0 || h <= 0) return -1;
    if (sx > INT32_MAX - w || sy > INT32_MAX - h ||
        dx > INT32_MAX - w || dy > INT32_MAX - h) {
        return -1;
    }
    if (!g_gl.GetError || !g_gl.BindFramebuffer || !g_gl.BindTexture || !g_gl.CopyTexSubImage3D) return -1;

    GLuint prev_read = msys_cache_peek_u32(
        MSYS_GLC_READ_FBO, GL_READ_FRAMEBUFFER_BINDING, &g_gl_cache.read_fbo
    );
    GLuint prev_tex = msys_cache_peek_active_tex2d_array();
    int read_changed = 0;
    int tex_changed = 0;
    GLenum err = GL_NO_ERROR;

    msys_drain_errors();
    if ((GLuint)src_fbo != prev_read) {
        g_gl.BindFramebuffer(GL_READ_FRAMEBUFFER, (GLuint)src_fbo);
        read_changed = 1;
        err = msys_gl_take_error();
    }
    if (err == GL_NO_ERROR && (GLuint)dst_tex_array != prev_tex) {
        g_gl.BindTexture(GL_TEXTURE_2D_ARRAY, (GLuint)dst_tex_array);
        tex_changed = 1;
        err = msys_gl_take_error();
    }
    if (err == GL_NO_ERROR) {
        g_gl.CopyTexSubImage3D(
            GL_TEXTURE_2D_ARRAY, 0,
            (GLint)dx, (GLint)dy, (GLint)layer,
            (GLint)sx, (GLint)sy,
            (GLsizei)w, (GLsizei)h
        );
        err = msys_gl_take_error();
    }

    if (tex_changed) {
        g_gl.BindTexture(GL_TEXTURE_2D_ARRAY, prev_tex);
    }
    if (read_changed) {
        g_gl.BindFramebuffer(GL_READ_FRAMEBUFFER, prev_read);
    }
    return err == GL_NO_ERROR ? 0 : -1;
}

static void msys_bind_tex_target_unit(GLenum target, uint32_t unit, uint32_t tex) {
    if (!g_gl.ready || !msys_tex_unit_valid(unit) || !g_gl.ActiveTexture || !g_gl.BindTexture) return;
    int active = msys_cache_active();
    int is_array = (target == GL_TEXTURE_2D_ARRAY);
    GLenum binding_pname = is_array ? GL_TEXTURE_BINDING_2D_ARRAY : GL_TEXTURE_BINDING_2D;

    if (unit < (uint32_t)MSYS_GL_TEX_UNITS) {
        uint32_t bit = 1u << unit;
        uint32_t *valid_mask = is_array ? &g_gl_cache.tex2d_array_valid_mask : &g_gl_cache.tex2d_valid_mask;
        uint32_t *cache_dirty = is_array ? &g_gl_cache.tex2d_array_dirty_mask : &g_gl_cache.tex2d_dirty_mask;
        GLuint *cache_arr = is_array ? g_gl_cache.tex2d_array : g_gl_cache.tex2d;
        int tracked = (g_state_depth > 0 && g_state_overflow == 0 && unit < (uint32_t)g_gl.tex_unit_count);

        /* Fast path: when both target texture and sampler=0 (if non-minimal) are already
         * known in MsysGlCache, skip glActiveTexture AND glBindTexture completely! */
        if (active && (*valid_mask & bit) != 0u && cache_arr[unit] == (GLuint)tex) {
            int need_sampler_unbind = 0;
            if (tracked) {
                const MsysGlState *st_peek = msys_state_at(g_state_depth - 1);
                if (st_peek->is_minimal == 0u && g_gl.BindSampler) {
                    if ((g_gl_cache.sampler_valid_mask & bit) == 0u || g_gl_cache.sampler[unit] != 0u) {
                        need_sampler_unbind = 1;
                    }
                }
            }
            if (!need_sampler_unbind) {
                g_gl_cache.calls_saved++;
                return;
            }
        }

        msys_cache_active_texture(unit);
        if (tracked) {
            MsysGlState *st = msys_state_at(g_state_depth - 1);
            uint32_t *saved_mask = is_array ? &st->tex2d_array_saved_mask : &st->tex2d_saved_mask;
            GLint *saved_arr = is_array ? st->tex2d_array : st->tex2d;
            if ((*saved_mask & bit) == 0u) {
                if (active && (*valid_mask & bit) != 0u) {
                    saved_arr[unit] = (GLint)cache_arr[unit];
                } else {
                    GLint tv = 0;
                    if (g_gl.GetIntegerv) g_gl.GetIntegerv(binding_pname, &tv);
                    saved_arr[unit] = tv;
                    if (active) {
                        cache_arr[unit] = msys_u32_id(tv);
                        *valid_mask |= bit;
                    }
                }
                *saved_mask |= bit;
            }
            if (st->is_minimal == 0u && g_gl.BindSampler) {
                if ((st->sampler_saved_mask & bit) == 0u) {
                    if (active && (g_gl_cache.sampler_valid_mask & bit) != 0u) {
                        st->sampler[unit] = (GLint)g_gl_cache.sampler[unit];
                    } else {
                        GLint sv = 0;
                        if (g_gl.GetIntegerv) g_gl.GetIntegerv(GL_SAMPLER_BINDING, &sv);
                        st->sampler[unit] = sv;
                        if (active) {
                            g_gl_cache.sampler[unit] = msys_u32_id(sv);
                            g_gl_cache.sampler_valid_mask |= bit;
                        }
                    }
                    st->sampler_saved_mask |= bit;
                }
                GLuint cur_s = (active && (g_gl_cache.sampler_valid_mask & bit) != 0u)
                    ? g_gl_cache.sampler[unit] : msys_u32_id(st->sampler[unit]);
                if (cur_s != 0u) {
                    g_gl.BindSampler((GLuint)unit, 0u);
                    if (active) g_gl_cache.sampler[unit] = 0u;
                    st->sampler_dirty_mask |= bit;
                }
            }
        }

        if (active && (*valid_mask & bit) != 0u && cache_arr[unit] == (GLuint)tex) {
            g_gl_cache.calls_saved++;
            return;
        }
        g_gl.BindTexture(target, (GLuint)tex);
        g_gl_cache.calls_issued++;
        if (active || is_array || unit >= 12u) {
            cache_arr[unit] = (GLuint)tex;
            *valid_mask |= bit;
        }
        if (!active && !is_array && unit < 12u) {
            if (g_state_depth == 0 && g_host_gl_shadow != NULL &&
                g_host_gl_shadow->magic == MSYS_HOST_GL_SHADOW_MAGIC) {
                g_host_gl_shadow->c_tex2d[unit] = tex;
                g_host_gl_shadow->c_tex2d_mask |= bit;
            } else {
                msys_host_shadow_invalidate_bits(MSYS_HGL_VALID_TEX0_11);
            }
        }
        if (tracked) {
            MsysGlState *st = msys_state_at(g_state_depth - 1);
            uint32_t *st_dirty = is_array ? &st->tex2d_array_dirty_mask : &st->tex2d_dirty_mask;
            *st_dirty |= bit;
            *cache_dirty = *st_dirty;
        }
        return;
    }
    msys_cache_active_texture(unit);
    g_gl.BindTexture(target, (GLuint)tex);
    g_gl_cache.calls_issued++;
}

void msys_gl_active_texture(uint32_t unit) {
    if (!g_gl.ready || !msys_tex_unit_valid(unit) || !g_gl.ActiveTexture) return;
    msys_cache_active_texture(unit);
}

void msys_gl_bind_tex_unit(uint32_t unit, uint32_t tex) {
    msys_bind_tex_target_unit(GL_TEXTURE_2D, unit, tex);
}

void msys_gl_bind_tex2d_array_unit(uint32_t unit, uint32_t tex) {
    msys_bind_tex_target_unit(GL_TEXTURE_2D_ARRAY, unit, tex);
}

uint32_t msys_gl_create_shadow_sampler(int32_t compare_pcf) {
    if (!g_gl.ready || !g_gl.GetError || !g_gl.GenSamplers || !g_gl.DeleteSamplers || !g_gl.SamplerParameteri) {
        return 0u;
    }
    GLuint s = 0u;
    msys_drain_errors();
    g_gl.GenSamplers(1, &s);
    if (s == 0u) return 0u;

    if (compare_pcf != 0) {
        g_gl.SamplerParameteri(s, GL_TEXTURE_COMPARE_MODE, (GLint)GL_COMPARE_REF_TO_TEXTURE);
        g_gl.SamplerParameteri(s, GL_TEXTURE_COMPARE_FUNC, (GLint)GL_LEQUAL);
        g_gl.SamplerParameteri(s, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        g_gl.SamplerParameteri(s, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    } else {
        g_gl.SamplerParameteri(s, GL_TEXTURE_COMPARE_MODE, GL_NONE);
        g_gl.SamplerParameteri(s, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        g_gl.SamplerParameteri(s, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
    }
    g_gl.SamplerParameteri(s, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    g_gl.SamplerParameteri(s, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);

    if (msys_gl_take_error() != GL_NO_ERROR) {
        g_gl.DeleteSamplers(1, &s);
        return 0u;
    }
    return (uint32_t)s;
}

uint32_t msys_gl_create_color_sampler(int32_t linear) {
    if (!g_gl.ready || !g_gl.GetError || !g_gl.GenSamplers || !g_gl.DeleteSamplers || !g_gl.SamplerParameteri) {
        return 0u;
    }
    GLuint s = 0u;
    msys_drain_errors();
    g_gl.GenSamplers(1, &s);
    if (s == 0u) return 0u;

    GLint filt = (linear != 0) ? GL_LINEAR : GL_NEAREST;
    g_gl.SamplerParameteri(s, GL_TEXTURE_COMPARE_MODE, GL_NONE);
    g_gl.SamplerParameteri(s, GL_TEXTURE_MIN_FILTER, filt);
    g_gl.SamplerParameteri(s, GL_TEXTURE_MAG_FILTER, filt);
    g_gl.SamplerParameteri(s, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
    g_gl.SamplerParameteri(s, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);

    if (msys_gl_take_error() != GL_NO_ERROR) {
        g_gl.DeleteSamplers(1, &s);
        return 0u;
    }
    return (uint32_t)s;
}

void msys_gl_delete_sampler(uint32_t s) {
    if (!g_gl.ready || s == 0u || !g_gl.DeleteSamplers) return;
    uint32_t cleared = 0u;
    for (uint32_t u = 0u; u < (uint32_t)MSYS_GL_TEX_UNITS; u++) {
        uint32_t bit = 1u << u;
        if ((g_gl_cache.sampler_valid_mask & bit) != 0u &&
            g_gl_cache.sampler[u] == (GLuint)s) {
            g_gl_cache.sampler_valid_mask &= ~bit;
            cleared = 1u;
        }
    }
    if (cleared != 0u) {
        g_gl_cache.invalidations++;
    }
    GLuint sid = (GLuint)s;
    g_gl.DeleteSamplers(1, &sid);
}

void msys_gl_bind_sampler_unit(uint32_t unit, uint32_t s) {
    if (!g_gl.ready || !msys_tex_unit_valid(unit) || !g_gl.BindSampler) return;
    if (unit < (uint32_t)MSYS_GL_TEX_UNITS) {
        int active = msys_cache_active();
        int samp_track = active || g_gl_cache.host_exclusives_seeded != 0u;
        uint32_t bit = 1u << unit;
        int tracked = (g_state_depth > 0 && g_state_overflow == 0 && unit < (uint32_t)g_gl.tex_unit_count);

        if (samp_track && (g_gl_cache.sampler_valid_mask & bit) != 0u &&
            g_gl_cache.sampler[unit] == (GLuint)s) {
            g_gl_cache.calls_saved++;
            return;
        }

        if (tracked) {
            MsysGlState *st = msys_state_at(g_state_depth - 1);
            if ((st->sampler_saved_mask & bit) == 0u) {
                if (samp_track && (g_gl_cache.sampler_valid_mask & bit) != 0u) {
                    st->sampler[unit] = (GLint)g_gl_cache.sampler[unit];
                    st->sampler_saved_mask |= bit;
                } else {
                    GLuint prev_unit = msys_cache_peek_active_unit();
                    int unit_changed = 0;
                    if (prev_unit != unit && g_gl.ActiveTexture) {
                        g_gl.ActiveTexture(GL_TEXTURE0 + (GLenum)unit);
                        unit_changed = 1;
                    }
                    if (g_gl.GetIntegerv && (prev_unit == unit || unit_changed)) {
                        GLint sv = 0;
                        g_gl.GetIntegerv(GL_SAMPLER_BINDING, &sv);
                        st->sampler[unit] = sv;
                        st->sampler_saved_mask |= bit;
                        if (samp_track) {
                            g_gl_cache.sampler[unit] = msys_u32_id(sv);
                            g_gl_cache.sampler_valid_mask |= bit;
                        }
                    }
                    if (unit_changed) {
                        g_gl.ActiveTexture(GL_TEXTURE0 + (GLenum)prev_unit);
                    }
                }
            }
        }

        if (samp_track && (g_gl_cache.sampler_valid_mask & bit) != 0u &&
            g_gl_cache.sampler[unit] == (GLuint)s) {
            g_gl_cache.calls_saved++;
            return;
        }
        g_gl.BindSampler((GLuint)unit, (GLuint)s);
        g_gl_cache.calls_issued++;
        if (samp_track) {
            g_gl_cache.sampler[unit] = (GLuint)s;
            g_gl_cache.sampler_valid_mask |= bit;
        }
        if (tracked) {
            MsysGlState *st = msys_state_at(g_state_depth - 1);
            if ((st->sampler_saved_mask & bit) != 0u) {
                st->sampler_dirty_mask |= bit;
            }
        }
        return;
    }
    g_gl.BindSampler((GLuint)unit, (GLuint)s);
    g_gl_cache.calls_issued++;
}

/* Creates a framebuffer attaching non-zero color0..color2 2D textures and an
 * optional depth attachment whose type is selected explicitly by depth_is_rbo
 * (non-zero attaches a renderbuffer; zero attaches a 2D texture) instead of
 * probing GL's separate texture and renderbuffer namespaces. */
uint32_t msys_gl_create_fbo_ex(
    uint32_t color0, uint32_t color1, uint32_t color2,
    uint32_t depth, int32_t depth_is_rbo
) {
    if (!g_gl.ready || (color0 == 0u && color1 == 0u && color2 == 0u && depth == 0u)) return 0;
    if (!g_gl.GenFramebuffers || !g_gl.BindFramebuffer || !g_gl.FramebufferTexture2D ||
        !g_gl.CheckFramebufferStatus || !g_gl.DeleteFramebuffers) {
        return 0;
    }
    if (depth != 0u && depth_is_rbo != 0 && !g_gl.FramebufferRenderbuffer) {
        return 0;
    }
    GLuint fbo = 0;
    g_gl.GenFramebuffers(1, &fbo);
    if (!fbo) return 0;

    GLint prev_fbo = 0;
    g_gl.GetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &prev_fbo);
    msys_drain_errors();
    g_gl.BindFramebuffer(GL_DRAW_FRAMEBUFFER, fbo);

    GLenum draw_bufs[3];
    GLsizei nbufs = 0;
    GLuint colors[3] = { color0, color1, color2 };
    for (int i = 0; i < 3; i++) {
        if (colors[i] != 0) {
            GLenum att = GL_COLOR_ATTACHMENT0 + (GLenum)i;
            g_gl.FramebufferTexture2D(GL_DRAW_FRAMEBUFFER, att, GL_TEXTURE_2D, colors[i], 0);
            draw_bufs[nbufs++] = att;
        }
    }
    if (g_gl.DrawBuffers) {
        if (nbufs > 0) {
            g_gl.DrawBuffers(nbufs, draw_bufs);
        } else {
            GLenum none = GL_NONE;
            g_gl.DrawBuffers(1, &none);
        }
    }
    if (depth != 0u) {
        if (depth_is_rbo != 0) {
            g_gl.FramebufferRenderbuffer(GL_DRAW_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, depth);
        } else {
            g_gl.FramebufferTexture2D(GL_DRAW_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_TEXTURE_2D, depth, 0);
        }
    }
    GLenum err = msys_gl_take_error();
    GLenum status = (err == GL_NO_ERROR)
        ? g_gl.CheckFramebufferStatus(GL_DRAW_FRAMEBUFFER)
        : 0u;
    g_gl.BindFramebuffer(GL_DRAW_FRAMEBUFFER, msys_u32_id(prev_fbo));
    if (err != GL_NO_ERROR || status != GL_FRAMEBUFFER_COMPLETE) {
        g_gl.DeleteFramebuffers(1, &fbo);
        return 0;
    }
    return fbo;
}

uint32_t msys_gl_create_fbo(uint32_t color0, uint32_t color1, uint32_t color2, uint32_t depth) {
    return msys_gl_create_fbo_ex(color0, color1, color2, depth, 0);
}

void msys_gl_delete_fbo(uint32_t fbo) {
    if (!g_gl.ready || fbo == 0u || !g_gl.DeleteFramebuffers) return;
    uint32_t cleared = 0u;
    if ((g_gl_cache.valid_mask & MSYS_GLC_DRAW_FBO) != 0u &&
        g_gl_cache.fbo == (GLuint)fbo) {
        g_gl_cache.valid_mask &= ~MSYS_GLC_DRAW_FBO;
        cleared = 1u;
    }
    if ((g_gl_cache.valid_mask & MSYS_GLC_READ_FBO) != 0u &&
        g_gl_cache.read_fbo == (GLuint)fbo) {
        g_gl_cache.valid_mask &= ~MSYS_GLC_READ_FBO;
        cleared = 1u;
    }
    if (cleared != 0u) {
        g_gl_cache.invalidations++;
    }
    g_gl.DeleteFramebuffers(1, &fbo);
}

uint32_t msys_gl_create_mrt_fbo(
    const uint32_t *color_tex,
    size_t color_count,
    uint32_t depth_tex,
    int32_t is_depth_stencil
) {
    if (!g_gl.ready || color_count > (size_t)MSYS_GL_MAX_DRAW_BUFFERS) return 0u;
    if (color_count > 0u && !color_tex) return 0u;
    int has_attachment = (depth_tex != 0u) ? 1 : 0;
    for (size_t i = 0u; i < color_count; i++) {
        if (color_tex[i] != 0u) {
            has_attachment = 1;
            break;
        }
    }
    if (!has_attachment) return 0u;
    if (!g_gl.GetError || !g_gl.GenFramebuffers || !g_gl.BindFramebuffer ||
        !g_gl.FramebufferTexture2D || !g_gl.DrawBuffers ||
        !g_gl.CheckFramebufferStatus || !g_gl.DeleteFramebuffers) {
        return 0u;
    }
    if ((color_count == 0u || color_tex[0] == 0u) && !g_gl.ReadBuffer) {
        return 0u;
    }

    GLuint fbo = 0u;
    g_gl.GenFramebuffers(1, &fbo);
    if (fbo == 0u) return 0u;

    GLuint prev_draw = msys_cache_peek_u32(
        MSYS_GLC_DRAW_FBO, GL_DRAW_FRAMEBUFFER_BINDING, &g_gl_cache.fbo
    );
    int draw_changed = 0;
    GLenum err = GL_NO_ERROR;
    GLenum status = 0u;

    msys_drain_errors();
    if (fbo != prev_draw) {
        g_gl.BindFramebuffer(GL_DRAW_FRAMEBUFFER, fbo);
        draw_changed = 1;
        err = msys_gl_take_error();
    }

    if (err == GL_NO_ERROR) {
        GLenum draw_bufs[MSYS_GL_MAX_DRAW_BUFFERS];
        GLenum first_color_att = GL_NONE;
        for (size_t i = 0u; i < color_count; i++) {
            if (color_tex[i] != 0u) {
                GLenum att = GL_COLOR_ATTACHMENT0 + (GLenum)i;
                g_gl.FramebufferTexture2D(
                    GL_DRAW_FRAMEBUFFER, att, GL_TEXTURE_2D, (GLuint)color_tex[i], 0
                );
                draw_bufs[i] = att;
                if (first_color_att == GL_NONE) {
                    first_color_att = att;
                }
            } else {
                draw_bufs[i] = GL_NONE;
            }
        }
        if (color_count > 0u) {
            g_gl.DrawBuffers((GLsizei)color_count, draw_bufs);
        } else {
            GLenum none = GL_NONE;
            g_gl.DrawBuffers(1, &none);
        }
        if (depth_tex != 0u) {
            GLenum d_att = (is_depth_stencil != 0)
                ? GL_DEPTH_STENCIL_ATTACHMENT : GL_DEPTH_ATTACHMENT;
            g_gl.FramebufferTexture2D(
                GL_DRAW_FRAMEBUFFER, d_att, GL_TEXTURE_2D, (GLuint)depth_tex, 0
            );
        }
        err = msys_gl_take_error();

        /* GL 3.3 Core requires GL_READ_BUFFER to reference an existing attachment or GL_NONE. */
        if (err == GL_NO_ERROR && first_color_att != GL_COLOR_ATTACHMENT0) {
            if (!g_gl.ReadBuffer) {
                err = GL_INVALID_OPERATION;
            } else {
                GLuint prev_read = msys_cache_peek_u32(
                    MSYS_GLC_READ_FBO, GL_READ_FRAMEBUFFER_BINDING, &g_gl_cache.read_fbo
                );
                int read_changed = 0;
                if (fbo != prev_read) {
                    g_gl.BindFramebuffer(GL_READ_FRAMEBUFFER, fbo);
                    read_changed = 1;
                    err = msys_gl_take_error();
                }
                if (err == GL_NO_ERROR) {
                    g_gl.ReadBuffer(first_color_att);
                    err = msys_gl_take_error();
                }
                if (read_changed) {
                    g_gl.BindFramebuffer(GL_READ_FRAMEBUFFER, prev_read);
                }
            }
        }
        if (err == GL_NO_ERROR) {
            status = g_gl.CheckFramebufferStatus(GL_DRAW_FRAMEBUFFER);
        }
    }

    if (draw_changed) {
        g_gl.BindFramebuffer(GL_DRAW_FRAMEBUFFER, prev_draw);
    }
    if (err != GL_NO_ERROR || status != GL_FRAMEBUFFER_COMPLETE) {
        msys_gl_delete_fbo((uint32_t)fbo);
        return 0u;
    }
    if (color_count > 1u) {
        g_gl.mrt_fbo_created = 1;
    }
    return (uint32_t)fbo;
}

uint32_t msys_gl_create_depth_rbo(int32_t w, int32_t h) {
    if (!g_gl.ready || w <= 0 || h <= 0) return 0u;
    if (!g_gl.GenRenderbuffers || !g_gl.BindRenderbuffer ||
        !g_gl.RenderbufferStorage || !g_gl.DeleteRenderbuffers) {
        return 0u;
    }
    GLuint rbo = 0u;
    g_gl.GenRenderbuffers(1, &rbo);
    if (rbo == 0u) return 0u;

    GLint prev_rbo = 0;
    if (g_gl.GetIntegerv) {
        g_gl.GetIntegerv(GL_RENDERBUFFER_BINDING, &prev_rbo);
    }
    msys_drain_errors();
    g_gl.BindRenderbuffer(GL_RENDERBUFFER, rbo);
    g_gl.RenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH24_STENCIL8, (GLsizei)w, (GLsizei)h);
    GLenum err = g_gl.GetError ? g_gl.GetError() : GL_NO_ERROR;
    g_gl.BindRenderbuffer(GL_RENDERBUFFER, msys_u32_id(prev_rbo));
    if (err != GL_NO_ERROR) {
        g_gl.DeleteRenderbuffers(1, &rbo);
        return 0u;
    }
    return rbo;
}

void msys_gl_delete_rbo(uint32_t rbo) {
    if (!g_gl.ready || rbo == 0u || !g_gl.DeleteRenderbuffers) return;
    GLuint id = (GLuint)rbo;
    g_gl.DeleteRenderbuffers(1, &id);
}

int32_t msys_gl_attach_fbo_depth_stencil_rbo(uint32_t fbo, uint32_t rbo) {
    if (!g_gl.ready || fbo == 0u || rbo == 0u) return 0;
    if (!g_gl.BindFramebuffer || !g_gl.FramebufferRenderbuffer || !g_gl.CheckFramebufferStatus) {
        return 0;
    }
    GLint prev_fbo = 0;
    if (g_gl.GetIntegerv) {
        g_gl.GetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &prev_fbo);
    }
    msys_drain_errors();
    g_gl.BindFramebuffer(GL_DRAW_FRAMEBUFFER, (GLuint)fbo);
    g_gl.FramebufferRenderbuffer(
        GL_DRAW_FRAMEBUFFER, GL_DEPTH_STENCIL_ATTACHMENT, GL_RENDERBUFFER, (GLuint)rbo
    );
    GLenum err = g_gl.GetError ? g_gl.GetError() : GL_NO_ERROR;
    GLenum status = (err == GL_NO_ERROR)
        ? g_gl.CheckFramebufferStatus(GL_DRAW_FRAMEBUFFER)
        : 0u;
    if (err == GL_NO_ERROR && status != GL_FRAMEBUFFER_COMPLETE) {
        g_gl.FramebufferRenderbuffer(
            GL_DRAW_FRAMEBUFFER, GL_DEPTH_STENCIL_ATTACHMENT, GL_RENDERBUFFER, 0u
        );
    }
    g_gl.BindFramebuffer(GL_DRAW_FRAMEBUFFER, msys_u32_id(prev_fbo));
    return (err == GL_NO_ERROR && status == GL_FRAMEBUFFER_COMPLETE) ? 1 : 0;
}

void msys_gl_bind_fbo(uint32_t fbo, int32_t w, int32_t h) {
    if (!g_gl.ready || !g_gl.BindFramebuffer) return;
    msys_cache_bind_fbo((GLuint)fbo);
    if (w > 0 && h > 0) msys_cache_viewport(0, 0, (GLsizei)w, (GLsizei)h);
}

static void msys_blit_impl(
    uint32_t src_fbo, uint32_t dst_fbo,
    int32_t sw, int32_t sh, int32_t dw, int32_t dh,
    GLbitfield mask, GLenum filter
) {
    if (!g_gl.ready || !g_gl.BlitFramebuffer || !g_gl.BindFramebuffer) return;
    if (sw <= 0 || sh <= 0 || dw <= 0 || dh <= 0) return;
    const int active = msys_cache_active();
    GLuint prev_read_u = 0u, prev_draw_u = 0u;
    if (active && (g_gl_cache.valid_mask & MSYS_GLC_READ_FBO) != 0ull) {
        prev_read_u = g_gl_cache.read_fbo;
    } else {
        GLint prev_read = 0;
        if (g_gl.GetIntegerv) g_gl.GetIntegerv(GL_READ_FRAMEBUFFER_BINDING, &prev_read);
        prev_read_u = msys_u32_id(prev_read);
        if (active) {
            g_gl_cache.read_fbo = prev_read_u;
            g_gl_cache.valid_mask |= MSYS_GLC_READ_FBO;
        }
    }
    if (active && (g_gl_cache.valid_mask & MSYS_GLC_DRAW_FBO) != 0ull) {
        prev_draw_u = g_gl_cache.fbo;
    } else {
        GLint prev_draw = 0;
        if (g_gl.GetIntegerv) g_gl.GetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &prev_draw);
        prev_draw_u = msys_u32_id(prev_draw);
        if (active) {
            g_gl_cache.fbo = prev_draw_u;
            g_gl_cache.valid_mask |= MSYS_GLC_DRAW_FBO;
        }
    }
    GLboolean sc = (active && (g_gl_cache.valid_mask & MSYS_GLC_SCISSOR_ENABLED) != 0ull)
        ? g_gl_cache.scissor_enabled
        : msys_scissor_is_enabled();
    if (sc) (void)msys_scissor_set(GL_FALSE);

    if (src_fbo != prev_read_u) g_gl.BindFramebuffer(GL_READ_FRAMEBUFFER, src_fbo);
    if (dst_fbo != prev_draw_u) g_gl.BindFramebuffer(GL_DRAW_FRAMEBUFFER, dst_fbo);
    g_gl.BlitFramebuffer(0, 0, sw, sh, 0, 0, dw, dh, mask, filter);

    if (sc) (void)msys_scissor_set(GL_TRUE);
    if (src_fbo != prev_read_u) g_gl.BindFramebuffer(GL_READ_FRAMEBUFFER, prev_read_u);
    if (dst_fbo != prev_draw_u) g_gl.BindFramebuffer(GL_DRAW_FRAMEBUFFER, prev_draw_u);
}

void msys_gl_blit_depth(uint32_t src_fbo, uint32_t dst_fbo, int32_t w, int32_t h) {
    msys_blit_impl(src_fbo, dst_fbo, w, h, w, h, GL_DEPTH_BUFFER_BIT, GL_NEAREST);
}

void msys_gl_blit_color(
    uint32_t src_fbo, uint32_t dst_fbo,
    int32_t sw, int32_t sh, int32_t dw, int32_t dh, int32_t linear
) {
    msys_blit_impl(src_fbo, dst_fbo, sw, sh, dw, dh, GL_COLOR_BUFFER_BIT,
        linear ? (GLenum)GL_LINEAR : (GLenum)GL_NEAREST);
}

uint32_t msys_gl_create_vao(void) {
    if (!g_gl.ready) return 0;
    GLuint vao = 0;
    g_gl.GenVertexArrays(1, &vao);
    msys_owned_vao_register(vao, 0u);
    return vao;
}

void msys_gl_delete_vao(uint32_t vao) {
    if (!g_gl.ready || vao == 0u || !g_gl.DeleteVertexArrays) return;
    msys_owned_vao_unregister((GLuint)vao);
    if (g_host_gl_shadow != NULL && g_host_gl_shadow->magic == MSYS_HOST_GL_SHADOW_MAGIC &&
        g_host_gl_shadow->vao == vao) {
        g_host_gl_shadow->vao = 0u;
        g_host_gl_shadow->element_buf = 0u;
        g_host_gl_shadow->valid_flags |= MSYS_HGL_VALID_ELEMENT_BUF;
    }
    if ((g_gl_cache.valid_mask & MSYS_GLC_VAO) != 0u &&
        g_gl_cache.vao == (GLuint)vao) {
        g_gl_cache.valid_mask &= ~(MSYS_GLC_VAO | MSYS_GLC_ELEMENT_BUF);
        g_gl_cache.invalidations++;
    }
    g_gl.DeleteVertexArrays(1, &vao);
}

void msys_gl_draw_fullscreen(uint32_t vao) {
    if (!g_gl.ready || !g_gl.BindVertexArray) return;
    if (vao == 0) {
        if (g_gl.empty_vao == 0) g_gl.GenVertexArrays(1, &g_gl.empty_vao);
        vao = g_gl.empty_vao;
        if (vao == 0) return;
    }
    msys_cache_bind_vao((GLuint)vao);
    msys_state_apply_baseline_if_pending();
    g_gl.DrawArrays(GL_TRIANGLES, 0, 3);
}

void msys_gl_draw_fullscreen_blended(
    uint32_t vao,
    uint32_t src_rgb, uint32_t dst_rgb,
    uint32_t src_alpha, uint32_t dst_alpha
) {
    if (!g_gl.ready || !g_gl.BindVertexArray) return;
    if (vao == 0u) {
        if (g_gl.empty_vao == 0u) g_gl.GenVertexArrays(1, &g_gl.empty_vao);
        vao = g_gl.empty_vao;
        if (vao == 0u) return;
    }
    /* Apply blend enable and factors without altering blend equation yet; the
     * block below saves, resets, and restores blend equations (including at depth 0). */
    msys_cache_set_cap(GL_BLEND, GL_TRUE);
    msys_cache_blend_func_separate(
        (GLenum)src_rgb, (GLenum)dst_rgb,
        (GLenum)src_alpha, (GLenum)dst_alpha,
        0
    );
    int manual_restore_eq = 0;
    int manual_restore_eq_cnt = 0;
    GLint prev_eq_rgb_i[MSYS_GL_MAX_DRAW_BUFFERS];
    GLint prev_eq_alpha_i[MSYS_GL_MAX_DRAW_BUFFERS];
    GLint prev_eq_rgb = (GLint)GL_FUNC_ADD;
    GLint prev_eq_alpha = (GLint)GL_FUNC_ADD;
    int use_indexed_eq = (g_gl.draw_buffer_count > 1 && msys_has_indexed_blend_eq());
    if (g_state_depth > 0 && g_state_overflow == 0) {
        if (use_indexed_eq) {
            msys_cache_blend_eq_add_all_scoped();
        } else {
            msys_cache_blend_eq_separate(GL_FUNC_ADD, GL_FUNC_ADD);
        }
    } else {
        if (use_indexed_eq) {
            int cnt = g_gl.draw_buffer_count;
            if (cnt > MSYS_GL_MAX_DRAW_BUFFERS) cnt = MSYS_GL_MAX_DRAW_BUFFERS;
            for (int bi = 0; bi < cnt; bi++) {
                GLint er = (GLint)GL_FUNC_ADD;
                GLint ea = (GLint)GL_FUNC_ADD;
                g_gl.GetIntegeri_v(GL_BLEND_EQUATION_RGB, (GLuint)bi, &er);
                g_gl.GetIntegeri_v(GL_BLEND_EQUATION_ALPHA, (GLuint)bi, &ea);
                prev_eq_rgb_i[bi] = er;
                prev_eq_alpha_i[bi] = ea;
            }
            if (!msys_can_set_blend_eq_indexed_all(prev_eq_rgb_i, prev_eq_alpha_i, cnt)) {
                use_indexed_eq = 0;
            } else {
                int changed_any = 0;
                for (int bi = 0; bi < cnt; bi++) {
                    if ((GLenum)prev_eq_rgb_i[bi] != GL_FUNC_ADD || (GLenum)prev_eq_alpha_i[bi] != GL_FUNC_ADD) {
                        msys_set_blend_eq_indexed((GLuint)bi, GL_FUNC_ADD, GL_FUNC_ADD);
                        g_gl_cache.calls_issued++;
                        changed_any = 1;
                    }
                }
                if (changed_any) {
                    manual_restore_eq_cnt = cnt;
                }
            }
        }
        if (!use_indexed_eq && (g_gl.BlendEquationSeparate || g_gl.BlendEquation)) {
            int have_prev = 0;
            if (g_gl.GetIntegerv) {
                g_gl.GetIntegerv(GL_BLEND_EQUATION_RGB, &prev_eq_rgb);
                if (g_gl.BlendEquationSeparate) {
                    g_gl.GetIntegerv(GL_BLEND_EQUATION_ALPHA, &prev_eq_alpha);
                } else {
                    prev_eq_alpha = prev_eq_rgb;
                }
                have_prev = 1;
            }
            if (!have_prev || (GLenum)prev_eq_rgb != GL_FUNC_ADD || (GLenum)prev_eq_alpha != GL_FUNC_ADD) {
                if (g_gl.BlendEquationSeparate) {
                    g_gl.BlendEquationSeparate(GL_FUNC_ADD, GL_FUNC_ADD);
                } else {
                    g_gl.BlendEquation(GL_FUNC_ADD);
                }
                g_gl_cache.calls_issued++;
                g_gl.indexed_dirty_mask &= ~MSYS_GLS_BLEND_EQ;
                if (have_prev && prev_eq_rgb > 0 && prev_eq_alpha > 0) {
                    manual_restore_eq = 1;
                }
            }
        }
    }
    msys_cache_bind_vao((GLuint)vao);
    msys_state_apply_baseline_if_pending();
    g_gl.DrawArrays(GL_TRIANGLES, 0, 3);
    if (manual_restore_eq_cnt > 0) {
        for (int bi = 0; bi < manual_restore_eq_cnt; bi++) {
            GLint er = prev_eq_rgb_i[bi];
            GLint ea = prev_eq_alpha_i[bi];
            if ((GLenum)er != GL_FUNC_ADD || (GLenum)ea != GL_FUNC_ADD) {
                if (er > 0 && ea > 0) {
                    msys_set_blend_eq_indexed((GLuint)bi, (GLenum)er, (GLenum)ea);
                    g_gl_cache.calls_issued++;
                } else {
                    g_gl_cache.valid_mask &= ~MSYS_GLC_BLEND_EQ;
                }
            }
        }
    } else if (manual_restore_eq) {
        if (g_gl.BlendEquationSeparate) {
            g_gl.BlendEquationSeparate((GLenum)prev_eq_rgb, (GLenum)prev_eq_alpha);
        } else if (g_gl.BlendEquation) {
            g_gl.BlendEquation((GLenum)prev_eq_rgb);
        }
        g_gl_cache.calls_issued++;
    }
}

uint32_t msys_gl_create_ui_vao(uint32_t vbo) {
    if (!g_gl.ready || vbo == 0 || !g_gl.BindVertexArray || !g_gl.BindBuffer ||
        !g_gl.EnableVertexAttribArray || !g_gl.VertexAttribPointer || !g_gl.VertexAttribDivisor) {
        return 0;
    }
    GLuint vao = 0;
    g_gl.GenVertexArrays(1, &vao);
    if (!vao) return 0;

    GLint prev_vao = 0, prev_vbo = 0;
    g_gl.GetIntegerv(GL_VERTEX_ARRAY_BINDING, &prev_vao);
    g_gl.GetIntegerv(GL_ARRAY_BUFFER_BINDING, &prev_vbo);

    g_gl.BindVertexArray(vao);
    g_gl.BindBuffer(GL_ARRAY_BUFFER, vbo);
    /* 40-byte UiInstance layout:
     * loc 0: vec4 (x, y, w, h) at offset 0
     * loc 1: vec4 normalized u16 (u0, v0, u1, v1) at offset 16
     * loc 2: vec4 normalized u8 (rgba LE bytes) at offset 24
     * loc 3: vec4 unnormalized u8 (radius_px, border_px, clip_idx, flags) at offset 28
     * loc 4: vec4 normalized u8 (rgba1 LE bytes: gradient/glint/shadow) at offset 32
     * loc 5: vec4 unnormalized u8 (aux0, aux1, aux2, aux3) at offset 36 */
    g_gl.EnableVertexAttribArray(0);
    g_gl.VertexAttribPointer(0, 4, GL_FLOAT, GL_FALSE, 40, (const void *)(uintptr_t)0);
    g_gl.VertexAttribDivisor(0, 1);

    g_gl.EnableVertexAttribArray(1);
    g_gl.VertexAttribPointer(1, 4, GL_UNSIGNED_SHORT, GL_TRUE, 40, (const void *)(uintptr_t)16);
    g_gl.VertexAttribDivisor(1, 1);

    g_gl.EnableVertexAttribArray(2);
    g_gl.VertexAttribPointer(2, 4, GL_UNSIGNED_BYTE, GL_TRUE, 40, (const void *)(uintptr_t)24);
    g_gl.VertexAttribDivisor(2, 1);

    g_gl.EnableVertexAttribArray(3);
    g_gl.VertexAttribPointer(3, 4, GL_UNSIGNED_BYTE, GL_FALSE, 40, (const void *)(uintptr_t)28);
    g_gl.VertexAttribDivisor(3, 1);

    g_gl.EnableVertexAttribArray(4);
    g_gl.VertexAttribPointer(4, 4, GL_UNSIGNED_BYTE, GL_TRUE, 40, (const void *)(uintptr_t)32);
    g_gl.VertexAttribDivisor(4, 1);

    g_gl.EnableVertexAttribArray(5);
    g_gl.VertexAttribPointer(5, 4, GL_UNSIGNED_BYTE, GL_FALSE, 40, (const void *)(uintptr_t)36);
    g_gl.VertexAttribDivisor(5, 1);

    g_gl.BindVertexArray(msys_u32_id(prev_vao));
    g_gl.BindBuffer(GL_ARRAY_BUFFER, msys_u32_id(prev_vbo));
    return vao;
}

uint32_t msys_gl_create_ui_vao_48(uint32_t inst_vbo) {
    if (!g_gl.ready || inst_vbo == 0u || !g_gl.GetError || !g_gl.GenVertexArrays ||
        !g_gl.DeleteVertexArrays || !g_gl.BindVertexArray || !g_gl.BindBuffer ||
        !g_gl.EnableVertexAttribArray || !g_gl.VertexAttribPointer ||
        !g_gl.VertexAttribDivisor) {
        return 0u;
    }
    GLuint vao = 0u;
    g_gl.GenVertexArrays(1, &vao);
    if (vao == 0u) return 0u;

    GLuint prev_vao = msys_cache_peek_u32(
        MSYS_GLC_VAO, GL_VERTEX_ARRAY_BINDING, &g_gl_cache.vao
    );
    if (prev_vao == vao) prev_vao = 0u;
    GLuint prev_vbo = msys_cache_peek_u32(
        MSYS_GLC_ARRAY_BUF, GL_ARRAY_BUFFER_BINDING, &g_gl_cache.array_buf
    );
    int vao_changed = 1;
    int vbo_changed = 0;
    GLenum err = GL_NO_ERROR;

    if (prev_vbo == (GLuint)inst_vbo) prev_vbo = 0u;
    msys_drain_errors();
    g_gl.BindVertexArray(vao);
    err = msys_gl_take_error();
    if (err == GL_NO_ERROR) {
        g_gl.BindBuffer(GL_ARRAY_BUFFER, (GLuint)inst_vbo);
        vbo_changed = ((GLuint)inst_vbo != prev_vbo) ? 1 : 0;
        err = msys_gl_take_error();
    }
    if (err == GL_NO_ERROR) {
        /* 48-byte UiInstance layout (all divisor 1):
         * loc 0: vec4 (x, y, w, h) at offset 0
         * loc 1: vec4 normalized u16 (u0, v0, u1, v1) at offset 16
         * loc 2: vec4 normalized u8 (rgba LE bytes) at offset 24
         * loc 3: vec4 unnormalized u8 (radius_px, border_px, tex_layer, flags) at offset 28
         * loc 4: vec4 normalized u8 (rgba1 LE bytes: gradient/glint/shadow) at offset 32
         * loc 5: vec4 unnormalized u8 (aux0, aux1, aux2, aux3) at offset 36
         * loc 6: vec4 unnormalized u16 (clip_x0, clip_y0, clip_x1, clip_y1) at offset 40 */
        g_gl.EnableVertexAttribArray(0);
        g_gl.VertexAttribPointer(0, 4, GL_FLOAT, GL_FALSE, 48, (const void *)(uintptr_t)0);
        g_gl.VertexAttribDivisor(0, 1);

        g_gl.EnableVertexAttribArray(1);
        g_gl.VertexAttribPointer(1, 4, GL_UNSIGNED_SHORT, GL_TRUE, 48, (const void *)(uintptr_t)16);
        g_gl.VertexAttribDivisor(1, 1);

        g_gl.EnableVertexAttribArray(2);
        g_gl.VertexAttribPointer(2, 4, GL_UNSIGNED_BYTE, GL_TRUE, 48, (const void *)(uintptr_t)24);
        g_gl.VertexAttribDivisor(2, 1);

        g_gl.EnableVertexAttribArray(3);
        g_gl.VertexAttribPointer(3, 4, GL_UNSIGNED_BYTE, GL_FALSE, 48, (const void *)(uintptr_t)28);
        g_gl.VertexAttribDivisor(3, 1);

        g_gl.EnableVertexAttribArray(4);
        g_gl.VertexAttribPointer(4, 4, GL_UNSIGNED_BYTE, GL_TRUE, 48, (const void *)(uintptr_t)32);
        g_gl.VertexAttribDivisor(4, 1);

        g_gl.EnableVertexAttribArray(5);
        g_gl.VertexAttribPointer(5, 4, GL_UNSIGNED_BYTE, GL_FALSE, 48, (const void *)(uintptr_t)36);
        g_gl.VertexAttribDivisor(5, 1);

        g_gl.EnableVertexAttribArray(6);
        g_gl.VertexAttribPointer(6, 4, GL_UNSIGNED_SHORT, GL_FALSE, 48, (const void *)(uintptr_t)40);
        g_gl.VertexAttribDivisor(6, 1);
        err = msys_gl_take_error();
    }

    if (vao_changed) {
        g_gl.BindVertexArray(prev_vao);
    }
    if (vbo_changed) {
        g_gl.BindBuffer(GL_ARRAY_BUFFER, prev_vbo);
    }
    if (err != GL_NO_ERROR) {
        msys_gl_delete_vao((uint32_t)vao);
        return 0u;
    }
    return (uint32_t)vao;
}

void msys_gl_draw_ui_instanced(
    uint32_t vao, uint32_t vbo,
    const uint8_t *instances, size_t instances_len, int32_t count
) {
    if (!g_gl.ready || vao == 0 || vbo == 0 || !instances || count <= 0) return;
    if (!g_gl.BindBuffer || !g_gl.BufferData || !g_gl.BindVertexArray || !g_gl.DrawArraysInstanced) return;
    size_t bytes = 0u;
    size_t draw_count = msys_clamp_inst_count(instances_len, (size_t)count, 40u, &bytes);
    if (draw_count == 0u) return;

    msys_cache_bind_buffer(GL_ARRAY_BUFFER, (GLuint)vbo);
    msys_upload_stream_buffer(GL_ARRAY_BUFFER, (GLuint)vbo, instances, bytes);

    msys_cache_set_cap(GL_BLEND, GL_TRUE);
    msys_cache_blend_eq_separate(GL_FUNC_ADD, GL_FUNC_ADD);
    msys_cache_blend_func(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    msys_cache_bind_vao((GLuint)vao);
    msys_state_apply_baseline_if_pending();
    g_gl.DrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, (GLsizei)draw_count);
}

uint32_t msys_gl_create_beam_vao(uint32_t inst_vbo) {
    if (!g_gl.ready || inst_vbo == 0 || !g_gl.BindVertexArray || !g_gl.BindBuffer ||
        !g_gl.EnableVertexAttribArray || !g_gl.VertexAttribPointer ||
        !g_gl.VertexAttribIPointer || !g_gl.VertexAttribDivisor) {
        return 0;
    }
    GLuint vao = 0;
    g_gl.GenVertexArrays(1, &vao);
    if (!vao) return 0;

    GLint prev_vao = 0, prev_vbo = 0;
    g_gl.GetIntegerv(GL_VERTEX_ARRAY_BINDING, &prev_vao);
    g_gl.GetIntegerv(GL_ARRAY_BUFFER_BINDING, &prev_vbo);

    g_gl.BindVertexArray(vao);
    g_gl.BindBuffer(GL_ARRAY_BUFFER, inst_vbo);
    /* 48-byte BeamSegment layout (divisor 1, matches VSH_BEAM):
     * loc 0: vec4 aStartWidth (rel_start.xyz, width) at offset 0
     * loc 1: vec4 aEndGlow (rel_end.xyz, glow_or_dash) at offset 16
     * loc 2: vec4 normalized u8 aColorStart (rgba LE) at offset 32
     * loc 3: vec4 normalized u8 aColorEnd (rgba LE) at offset 36
     * loc 4: uvec4 integer u16 aUvFlags (flags, u_scroll, v_scale, pad) at offset 40 */
    g_gl.EnableVertexAttribArray(0);
    g_gl.VertexAttribPointer(0, 4, GL_FLOAT, GL_FALSE, 48, (const void *)(uintptr_t)0);
    g_gl.VertexAttribDivisor(0, 1);

    g_gl.EnableVertexAttribArray(1);
    g_gl.VertexAttribPointer(1, 4, GL_FLOAT, GL_FALSE, 48, (const void *)(uintptr_t)16);
    g_gl.VertexAttribDivisor(1, 1);

    g_gl.EnableVertexAttribArray(2);
    g_gl.VertexAttribPointer(2, 4, GL_UNSIGNED_BYTE, GL_TRUE, 48, (const void *)(uintptr_t)32);
    g_gl.VertexAttribDivisor(2, 1);

    g_gl.EnableVertexAttribArray(3);
    g_gl.VertexAttribPointer(3, 4, GL_UNSIGNED_BYTE, GL_TRUE, 48, (const void *)(uintptr_t)36);
    g_gl.VertexAttribDivisor(3, 1);

    g_gl.EnableVertexAttribArray(4);
    g_gl.VertexAttribIPointer(4, 4, GL_UNSIGNED_SHORT, 48, (const void *)(uintptr_t)40);
    g_gl.VertexAttribDivisor(4, 1);

    g_gl.BindVertexArray(msys_u32_id(prev_vao));
    g_gl.BindBuffer(GL_ARRAY_BUFFER, msys_u32_id(prev_vbo));
    return vao;
}

void msys_gl_draw_beams_instanced(
    uint32_t prog, uint32_t vao, uint32_t inst_vbo,
    const uint8_t *data, size_t data_len, uint32_t count,
    uint32_t ubo_buf, uint32_t additive
) {
    if (!g_gl.ready || prog == 0 || vao == 0 || inst_vbo == 0 || !data || count == 0) return;
    if (!g_gl.BindBuffer || !g_gl.BufferData || !g_gl.BindVertexArray || !g_gl.DrawArraysInstanced) return;
    if (g_state_depth >= MSYS_GL_STATE_MAX_DEPTH || g_state_overflow > 0) return;
    size_t bytes = 0u;
    size_t draw_count = msys_clamp_inst_count(data_len, (size_t)count, 48u, &bytes);
    if (draw_count == 0u) return;

    msys_gl_save_state();

    msys_cache_set_cap(GL_DEPTH_TEST, GL_TRUE);
    msys_cache_depth_func(GL_LEQUAL);
    msys_cache_depth_mask(GL_FALSE);
    msys_cache_set_cap(GL_CULL_FACE, GL_FALSE);
    msys_cache_set_cap(GL_BLEND, GL_TRUE);
    msys_cache_blend_eq_separate(GL_FUNC_ADD, GL_FUNC_ADD);
    GLenum dst = additive != 0 ? GL_ONE : GL_ONE_MINUS_SRC_ALPHA;
    msys_cache_blend_func(GL_SRC_ALPHA, dst);

    msys_cache_bind_buffer(GL_ARRAY_BUFFER, (GLuint)inst_vbo);
    msys_upload_stream_buffer(GL_ARRAY_BUFFER, (GLuint)inst_vbo, data, bytes);
    if (ubo_buf != 0u) {
        msys_gl_bind_ubo_base(7u, ubo_buf, 0u, 0u);
    }
    msys_cache_use_program((GLuint)prog);
    msys_cache_bind_vao((GLuint)vao);
    msys_state_apply_baseline_if_pending();
    g_gl.DrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, (GLsizei)draw_count);

    msys_gl_restore_state();
}

uint32_t msys_gl_create_mesh_vao(uint32_t vert_vbo, uint32_t idx_ebo, uint32_t inst_vbo) {
    if (!g_gl.ready || vert_vbo == 0 || idx_ebo == 0 || inst_vbo == 0 ||
        !g_gl.BindVertexArray || !g_gl.BindBuffer || !g_gl.EnableVertexAttribArray ||
        !g_gl.VertexAttribPointer || !g_gl.VertexAttribIPointer || !g_gl.VertexAttribDivisor) {
        return 0;
    }
    GLuint vao = 0;
    g_gl.GenVertexArrays(1, &vao);
    if (!vao) return 0;

    GLint prev_vao = 0, prev_vbo = 0, prev_ebo = 0;
    g_gl.GetIntegerv(GL_VERTEX_ARRAY_BINDING, &prev_vao);
    g_gl.GetIntegerv(GL_ARRAY_BUFFER_BINDING, &prev_vbo);
    if (prev_vao != 0 || !g_gl.is_core_profile) {
        g_gl.GetIntegerv(GL_ELEMENT_ARRAY_BUFFER_BINDING, &prev_ebo);
    }

    g_gl.BindVertexArray(vao);
    g_gl.BindBuffer(GL_ELEMENT_ARRAY_BUFFER, idx_ebo);

    /* 32-byte MeshVertex layout (divisor 0, matches VSH_INSTANCED_MESH):
     * loc 0: vec3 aPos (f32x3) at offset 0
     * loc 1: vec4 aOctNormTan (norm i16x4) at offset 12
     * loc 2: vec2 aUv (norm u16x2) at offset 20
     * loc 3: uvec4 aJoints (integer u8x4) at offset 24
     * loc 4: vec4 aWeights (norm u8x4) at offset 28 */
    g_gl.BindBuffer(GL_ARRAY_BUFFER, vert_vbo);

    g_gl.EnableVertexAttribArray(0);
    g_gl.VertexAttribPointer(0, 3, GL_FLOAT, GL_FALSE, 32, (const void *)(uintptr_t)0);
    g_gl.VertexAttribDivisor(0, 0);

    g_gl.EnableVertexAttribArray(1);
    g_gl.VertexAttribPointer(1, 4, GL_SHORT, GL_TRUE, 32, (const void *)(uintptr_t)12);
    g_gl.VertexAttribDivisor(1, 0);

    g_gl.EnableVertexAttribArray(2);
    g_gl.VertexAttribPointer(2, 2, GL_UNSIGNED_SHORT, GL_TRUE, 32, (const void *)(uintptr_t)20);
    g_gl.VertexAttribDivisor(2, 0);

    g_gl.EnableVertexAttribArray(3);
    g_gl.VertexAttribIPointer(3, 4, GL_UNSIGNED_BYTE, 32, (const void *)(uintptr_t)24);
    g_gl.VertexAttribDivisor(3, 0);

    g_gl.EnableVertexAttribArray(4);
    g_gl.VertexAttribPointer(4, 4, GL_UNSIGNED_BYTE, GL_TRUE, 32, (const void *)(uintptr_t)28);
    g_gl.VertexAttribDivisor(4, 0);

    /* 64-byte MeshInstance layout (divisor 1, matches VSH_INSTANCED_MESH):
     * loc 5: vec4 aRelPosSx (f32x4) at offset 0
     * loc 6: vec4 aQuat (f32x4) at offset 16
     * loc 7: vec2 aScaleYz (f32x2) at offset 32
     * loc 8: vec4 aUvRect (norm u16x4) at offset 40
     * loc 9: vec4 aColor (norm u8x4 LE) at offset 48
     * loc 10: vec4 aLightMat (norm u8x4) at offset 52
     * loc 11: uvec4 aMeta (integer u16x4) at offset 56 */
    g_gl.BindBuffer(GL_ARRAY_BUFFER, inst_vbo);

    g_gl.EnableVertexAttribArray(5);
    g_gl.VertexAttribPointer(5, 4, GL_FLOAT, GL_FALSE, 64, (const void *)(uintptr_t)0);
    g_gl.VertexAttribDivisor(5, 1);

    g_gl.EnableVertexAttribArray(6);
    g_gl.VertexAttribPointer(6, 4, GL_FLOAT, GL_FALSE, 64, (const void *)(uintptr_t)16);
    g_gl.VertexAttribDivisor(6, 1);

    g_gl.EnableVertexAttribArray(7);
    g_gl.VertexAttribPointer(7, 2, GL_FLOAT, GL_FALSE, 64, (const void *)(uintptr_t)32);
    g_gl.VertexAttribDivisor(7, 1);

    g_gl.EnableVertexAttribArray(8);
    g_gl.VertexAttribPointer(8, 4, GL_UNSIGNED_SHORT, GL_TRUE, 64, (const void *)(uintptr_t)40);
    g_gl.VertexAttribDivisor(8, 1);

    g_gl.EnableVertexAttribArray(9);
    g_gl.VertexAttribPointer(9, 4, GL_UNSIGNED_BYTE, GL_TRUE, 64, (const void *)(uintptr_t)48);
    g_gl.VertexAttribDivisor(9, 1);

    g_gl.EnableVertexAttribArray(10);
    g_gl.VertexAttribPointer(10, 4, GL_UNSIGNED_BYTE, GL_TRUE, 64, (const void *)(uintptr_t)52);
    g_gl.VertexAttribDivisor(10, 1);

    g_gl.EnableVertexAttribArray(11);
    g_gl.VertexAttribIPointer(11, 4, GL_UNSIGNED_SHORT, 64, (const void *)(uintptr_t)56);
    g_gl.VertexAttribDivisor(11, 1);

    /* Restore prior VAO first so idx_ebo stays attached to vao; only restore
     * GL_ELEMENT_ARRAY_BUFFER when a VAO is active or on a compat context. */
    GLuint prev_vao_u = msys_u32_id(prev_vao);
    g_gl.BindVertexArray(prev_vao_u);
    if (prev_vao_u != 0u || !g_gl.is_core_profile) {
        g_gl.BindBuffer(GL_ELEMENT_ARRAY_BUFFER, msys_u32_id(prev_ebo));
    }
    g_gl.BindBuffer(GL_ARRAY_BUFFER, msys_u32_id(prev_vbo));
    return vao;
}

void msys_gl_draw_meshes_instanced(
    uint32_t prog, uint32_t vao, uint32_t idx_count, uint32_t inst_vbo,
    const uint8_t *inst_data, size_t inst_data_len, uint32_t inst_count,
    uint32_t ubo_buf, uint32_t bone_ubo_buf,
    uint32_t atlas_tex, uint32_t mat_lut_tex, uint32_t lightmap_tex
) {
    if (!g_gl.ready || prog == 0 || vao == 0 || idx_count == 0 || inst_vbo == 0 ||
        !inst_data || inst_count == 0 || idx_count > (uint32_t)INT32_MAX) {
        return;
    }
    if (!g_gl.BindBuffer || !g_gl.BufferData || !g_gl.BindVertexArray || !g_gl.DrawElementsInstanced) return;
    if (g_state_depth >= MSYS_GL_STATE_MAX_DEPTH || g_state_overflow > 0) return;
    size_t bytes = 0u;
    size_t draw_count = msys_clamp_inst_count(inst_data_len, (size_t)inst_count, 64u, &bytes);
    if (draw_count == 0u) return;

    msys_gl_save_state();

    msys_cache_set_cap(GL_DEPTH_TEST, GL_TRUE);
    msys_cache_depth_func(GL_LEQUAL);
    msys_cache_depth_mask(GL_TRUE);
    msys_cache_set_cap(GL_CULL_FACE, GL_TRUE);
    msys_cache_set_cap(GL_BLEND, GL_FALSE);

    msys_cache_bind_buffer(GL_ARRAY_BUFFER, (GLuint)inst_vbo);
    msys_upload_stream_buffer(GL_ARRAY_BUFFER, (GLuint)inst_vbo, inst_data, bytes);
    if (ubo_buf != 0u) {
        msys_gl_bind_ubo_base(7u, ubo_buf, 0u, 0u);
    }
    if (bone_ubo_buf != 0u) {
        msys_gl_bind_ubo_base(6u, bone_ubo_buf, 0u, 0u);
    }

    msys_gl_bind_tex_unit(0u, atlas_tex);
    msys_gl_bind_tex_unit(1u, mat_lut_tex);
    msys_gl_bind_tex_unit(2u, lightmap_tex);
    msys_cache_active_texture(0u);

    msys_cache_use_program((GLuint)prog);
    msys_cache_bind_vao((GLuint)vao);
    msys_state_apply_baseline_if_pending();
    g_gl.DrawElementsInstanced(
        GL_TRIANGLES, (GLsizei)idx_count, GL_UNSIGNED_INT, (const void *)0, (GLsizei)draw_count
    );

    msys_gl_restore_state();
}

uint32_t msys_gl_create_particle_vao(uint32_t inst_vbo) {
    if (!g_gl.ready || inst_vbo == 0 || !g_gl.BindVertexArray || !g_gl.BindBuffer ||
        !g_gl.EnableVertexAttribArray || !g_gl.VertexAttribPointer ||
        !g_gl.VertexAttribIPointer || !g_gl.VertexAttribDivisor) {
        return 0;
    }
    GLuint vao = 0;
    g_gl.GenVertexArrays(1, &vao);
    if (!vao) return 0;

    GLint prev_vao = 0, prev_vbo = 0;
    g_gl.GetIntegerv(GL_VERTEX_ARRAY_BINDING, &prev_vao);
    g_gl.GetIntegerv(GL_ARRAY_BUFFER_BINDING, &prev_vbo);

    g_gl.BindVertexArray(vao);
    g_gl.BindBuffer(GL_ARRAY_BUFFER, inst_vbo);
    /* 32-byte ParticleInstance layout (divisor 1, matches VSH_PARTICLE):
     * loc 0: vec4 aRelPosSize (rel_x, rel_y, rel_z, size) at offset 0
     * loc 1: float aRot (rot radians) at offset 16
     * loc 2: uvec2 aSprite (integer u16x2: sprite_id, pad_u16) at offset 20
     * loc 3: vec4 aColor (norm u8x4 LE rgba_le) at offset 24
     * loc 4: uvec4 aParams (integer u8x4: emissive, blend, pad0, pad1) at offset 28 */
    g_gl.EnableVertexAttribArray(0);
    g_gl.VertexAttribPointer(0, 4, GL_FLOAT, GL_FALSE, 32, (const void *)(uintptr_t)0);
    g_gl.VertexAttribDivisor(0, 1);

    g_gl.EnableVertexAttribArray(1);
    g_gl.VertexAttribPointer(1, 1, GL_FLOAT, GL_FALSE, 32, (const void *)(uintptr_t)16);
    g_gl.VertexAttribDivisor(1, 1);

    g_gl.EnableVertexAttribArray(2);
    g_gl.VertexAttribIPointer(2, 2, GL_UNSIGNED_SHORT, 32, (const void *)(uintptr_t)20);
    g_gl.VertexAttribDivisor(2, 1);

    g_gl.EnableVertexAttribArray(3);
    g_gl.VertexAttribPointer(3, 4, GL_UNSIGNED_BYTE, GL_TRUE, 32, (const void *)(uintptr_t)24);
    g_gl.VertexAttribDivisor(3, 1);

    g_gl.EnableVertexAttribArray(4);
    g_gl.VertexAttribIPointer(4, 4, GL_UNSIGNED_BYTE, 32, (const void *)(uintptr_t)28);
    g_gl.VertexAttribDivisor(4, 1);

    g_gl.BindVertexArray(msys_u32_id(prev_vao));
    g_gl.BindBuffer(GL_ARRAY_BUFFER, msys_u32_id(prev_vbo));
    return vao;
}

void msys_gl_draw_particles_instanced(
    uint32_t prog, uint32_t vao, uint32_t inst_vbo,
    const uint8_t *data, size_t data_len, uint32_t count,
    uint32_t ubo_buf, uint32_t atlas_tex, uint32_t blend_mode
) {
    if (!g_gl.ready || prog == 0 || vao == 0 || inst_vbo == 0 || !data || count == 0) return;
    if (!g_gl.BindBuffer || !g_gl.BufferData || !g_gl.BindVertexArray || !g_gl.DrawArraysInstanced) return;
    if (g_state_depth >= MSYS_GL_STATE_MAX_DEPTH || g_state_overflow > 0) return;
    size_t bytes = 0u;
    size_t draw_count = msys_clamp_inst_count(data_len, (size_t)count, 32u, &bytes);
    if (draw_count == 0u) return;

    msys_gl_save_state();

    msys_cache_set_cap(GL_DEPTH_TEST, GL_TRUE);
    msys_cache_depth_func(GL_LEQUAL);
    msys_cache_set_cap(GL_CULL_FACE, GL_FALSE);
    if (blend_mode == 0u) {
        msys_cache_depth_mask(GL_TRUE);
        msys_cache_set_cap(GL_BLEND, GL_FALSE);
    } else {
        msys_cache_depth_mask(GL_FALSE);
        msys_cache_set_cap(GL_BLEND, GL_TRUE);
        msys_cache_blend_eq_separate(GL_FUNC_ADD, GL_FUNC_ADD);
        /* blend_mode 2 (Additive) receives premultiplied vec4(rgb * a, a) from
         * FSH_PARTICLE; use GL_ONE / GL_ONE so alpha attenuates once instead of
         * twice and preserves additive energy cleanly. */
        GLenum src = (blend_mode == 2u) ? GL_ONE : GL_SRC_ALPHA;
        GLenum dst = (blend_mode == 2u) ? GL_ONE : GL_ONE_MINUS_SRC_ALPHA;
        msys_cache_blend_func(src, dst);
    }

    msys_cache_bind_buffer(GL_ARRAY_BUFFER, (GLuint)inst_vbo);
    msys_upload_stream_buffer(GL_ARRAY_BUFFER, (GLuint)inst_vbo, data, bytes);
    if (ubo_buf != 0u) {
        msys_gl_bind_ubo_base(7u, ubo_buf, 0u, 0u);
    }

    msys_gl_bind_tex_unit(0u, atlas_tex);

    msys_cache_use_program((GLuint)prog);
    msys_cache_bind_vao((GLuint)vao);
    msys_state_apply_baseline_if_pending();
    g_gl.DrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, (GLsizei)draw_count);

    msys_gl_restore_state();
}

typedef struct MsysChunkQuad {
    uint32_t pos_face;
    uint16_t tex_id;
    uint8_t ao_bits;
    uint8_t light_sky;
    uint32_t light_blk;
    uint32_t tint_rgba;
} MsysChunkQuad;

_Static_assert(sizeof(MsysChunkQuad) == 16u, "MsysChunkQuad must stay 16 bytes");
_Static_assert(offsetof(MsysChunkQuad, pos_face) == 0u, "pos_face offset");
_Static_assert(offsetof(MsysChunkQuad, tex_id) == 4u, "tex_id offset");
_Static_assert(offsetof(MsysChunkQuad, ao_bits) == 6u, "ao_bits offset");
_Static_assert(offsetof(MsysChunkQuad, light_sky) == 7u, "light_sky offset");
_Static_assert(offsetof(MsysChunkQuad, light_blk) == 8u, "light_blk offset");
_Static_assert(offsetof(MsysChunkQuad, tint_rgba) == 12u, "tint_rgba offset");

uint32_t msys_gl_create_chunk_vao(uint32_t quad_vbo) {
    if (!g_gl.ready || quad_vbo == 0 || !g_gl.BindVertexArray || !g_gl.BindBuffer ||
        !g_gl.EnableVertexAttribArray || !g_gl.VertexAttribIPointer || !g_gl.VertexAttribDivisor) {
        return 0;
    }
    GLuint vao = 0;
    g_gl.GenVertexArrays(1, &vao);
    if (!vao) return 0;

    GLint prev_vao = 0, prev_vbo = 0;
    g_gl.GetIntegerv(GL_VERTEX_ARRAY_BINDING, &prev_vao);
    g_gl.GetIntegerv(GL_ARRAY_BUFFER_BINDING, &prev_vbo);

    g_gl.BindVertexArray(vao);
    g_gl.BindBuffer(GL_ARRAY_BUFFER, quad_vbo);
    /* 16-byte ChunkQuad layout (divisor 1, matches packages/engine/chunk/mesher.blood
     * and VSH_CHUNK_QUAD 1:1 with zero re-packing):
     * loc 0: uint  aPosFace  (integer u32) at offset 0
     * loc 1: uint  aTexId    (integer u16) at offset 4
     * loc 2: uvec2 aAoSky    (integer u8x2: ao_bits, light_sky) at offset 6
     * loc 3: uint  aLightBlk (integer u32: 4x4-bit corner block light) at offset 8
     * loc 4: uint  aTintRgba (integer u32: canonical 0xRRGGBBAA tint) at offset 12 */
    g_gl.EnableVertexAttribArray(0);
    g_gl.VertexAttribIPointer(0, 1, GL_UNSIGNED_INT, 16, (const void *)(uintptr_t)0);
    g_gl.VertexAttribDivisor(0, 1);

    g_gl.EnableVertexAttribArray(1);
    g_gl.VertexAttribIPointer(1, 1, GL_UNSIGNED_SHORT, 16, (const void *)(uintptr_t)4);
    g_gl.VertexAttribDivisor(1, 1);

    g_gl.EnableVertexAttribArray(2);
    g_gl.VertexAttribIPointer(2, 2, GL_UNSIGNED_BYTE, 16, (const void *)(uintptr_t)6);
    g_gl.VertexAttribDivisor(2, 1);

    g_gl.EnableVertexAttribArray(3);
    g_gl.VertexAttribIPointer(3, 1, GL_UNSIGNED_INT, 16, (const void *)(uintptr_t)8);
    g_gl.VertexAttribDivisor(3, 1);

    g_gl.EnableVertexAttribArray(4);
    g_gl.VertexAttribIPointer(4, 1, GL_UNSIGNED_INT, 16, (const void *)(uintptr_t)12);
    g_gl.VertexAttribDivisor(4, 1);

    /* Restore VAO before VBO; never touch GL_ELEMENT_ARRAY_BUFFER so Core
     * profile contexts with prev_vao == 0 remain error-free. */
    g_gl.BindVertexArray(prev_vao > 0 ? (GLuint)prev_vao : 0u);
    g_gl.BindBuffer(GL_ARRAY_BUFFER, prev_vbo > 0 ? (GLuint)prev_vbo : 0u);
    return vao;
}

typedef struct MsysTerrainVertex {
    uint32_t pos_xy_sec;
    uint32_t pos_z_light_flags;
    uint16_t u;
    uint16_t v;
    uint32_t color_rgba8;
} MsysTerrainVertex;

_Static_assert(sizeof(MsysTerrainVertex) == 16u, "MsysTerrainVertex must stay 16 bytes");
_Static_assert(offsetof(MsysTerrainVertex, pos_xy_sec) == 0u, "pos_xy_sec offset");
_Static_assert(offsetof(MsysTerrainVertex, pos_z_light_flags) == 4u, "pos_z_light_flags offset");
_Static_assert(offsetof(MsysTerrainVertex, u) == 8u, "u offset");
_Static_assert(offsetof(MsysTerrainVertex, v) == 10u, "v offset");
_Static_assert(offsetof(MsysTerrainVertex, color_rgba8) == 12u, "color_rgba8 offset");

uint32_t msys_gl_create_terrain_region_vao(uint32_t vbo, uint32_t ebo) {
    if (!g_gl.ready || vbo == 0u || ebo == 0u || !g_gl.GetError || !g_gl.GenVertexArrays ||
        !g_gl.DeleteVertexArrays || !g_gl.BindVertexArray || !g_gl.BindBuffer ||
        !g_gl.EnableVertexAttribArray || !g_gl.VertexAttribPointer ||
        !g_gl.VertexAttribIPointer) {
        return 0u;
    }
    GLuint vao = 0u;
    g_gl.GenVertexArrays(1, &vao);
    if (vao == 0u) return 0u;

    GLuint prev_vao = msys_cache_peek_u32(
        MSYS_GLC_VAO, GL_VERTEX_ARRAY_BINDING, &g_gl_cache.vao
    );
    if (prev_vao == vao) prev_vao = 0u;
    GLuint prev_vbo = msys_cache_peek_u32(
        MSYS_GLC_ARRAY_BUF, GL_ARRAY_BUFFER_BINDING, &g_gl_cache.array_buf
    );
    GLuint prev_ebo = 0u;
    int have_prev_ebo = (prev_vao != 0u || !g_gl.is_core_profile) ? 1 : 0;
    if (have_prev_ebo) {
        prev_ebo = msys_cache_peek_u32(
            MSYS_GLC_ELEMENT_BUF, GL_ELEMENT_ARRAY_BUFFER_BINDING, &g_gl_cache.element_buf
        );
    }

    int vao_changed = 1;
    int vbo_changed = 0;
    GLenum err = GL_NO_ERROR;

    msys_drain_errors();
    g_gl.BindVertexArray(vao);
    err = msys_gl_take_error();
    if (err == GL_NO_ERROR) {
        /* GL_ELEMENT_ARRAY_BUFFER is VAO-local state: always bind on the new VAO. */
        g_gl.BindBuffer(GL_ELEMENT_ARRAY_BUFFER, (GLuint)ebo);
        err = msys_gl_take_error();
    }
    if (err == GL_NO_ERROR) {
        g_gl.BindBuffer(GL_ARRAY_BUFFER, (GLuint)vbo);
        vbo_changed = ((GLuint)vbo != prev_vbo) ? 1 : 0;
        err = msys_gl_take_error();
    }
    if (err == GL_NO_ERROR) {
        /* 16-byte TerrainVertex layout (divisor 0, matches chunk.TerrainVertex and VSH_TERRAIN_REGION):
         * loc 0: uint aPosXySec       (integer u32)     at offset 0
         * loc 1: uint aPosZLightFlags (integer u32)     at offset 4
         * loc 2: vec2 aUv             (normalized u16x2) at offset 8
         * loc 3: uint aColor          (integer u32)     at offset 12 */
        g_gl.EnableVertexAttribArray(0);
        g_gl.VertexAttribIPointer(0, 1, GL_UNSIGNED_INT, 16, (const void *)(uintptr_t)0);

        g_gl.EnableVertexAttribArray(1);
        g_gl.VertexAttribIPointer(1, 1, GL_UNSIGNED_INT, 16, (const void *)(uintptr_t)4);

        g_gl.EnableVertexAttribArray(2);
        g_gl.VertexAttribPointer(2, 2, GL_UNSIGNED_SHORT, GL_TRUE, 16, (const void *)(uintptr_t)8);

        g_gl.EnableVertexAttribArray(3);
        g_gl.VertexAttribIPointer(3, 1, GL_UNSIGNED_INT, 16, (const void *)(uintptr_t)12);

        if (g_gl.VertexAttribDivisor) {
            g_gl.VertexAttribDivisor(0, 0);
            g_gl.VertexAttribDivisor(1, 0);
            g_gl.VertexAttribDivisor(2, 0);
            g_gl.VertexAttribDivisor(3, 0);
        }
        err = msys_gl_take_error();
    }

    /* Restore prior VAO first so ebo stays attached to vao; verify prev_vao is still
     * a live VAO so a failed BindVertexArray can never overwrite vao's own EBO. */
    if (prev_vao != 0u && g_gl.IsVertexArray && !g_gl.IsVertexArray(prev_vao)) {
        prev_vao = 0u;
        have_prev_ebo = g_gl.is_core_profile ? 0 : 1;
        prev_ebo = 0u;
    }
    if (vao_changed) {
        g_gl.BindVertexArray(prev_vao);
    }
    if (vbo_changed) {
        g_gl.BindBuffer(GL_ARRAY_BUFFER, prev_vbo);
    }
    if (have_prev_ebo) {
        g_gl.BindBuffer(GL_ELEMENT_ARRAY_BUFFER, prev_ebo);
    }
    if (err != GL_NO_ERROR) {
        msys_gl_delete_vao((uint32_t)vao);
        return 0u;
    }
    msys_owned_vao_register(vao, (GLuint)ebo);
    return (uint32_t)vao;
}

typedef struct MsysTerrainVertex20 {
    uint16_t pos_x;
    uint16_t pos_y;
    uint16_t pos_z;
    uint16_t pos_pad;
    uint32_t color_abgr8;
    uint16_t uv_u;
    uint16_t uv_v;
    uint8_t light_block;
    uint8_t light_sky;
    uint8_t material_bits;
    uint8_t chunk_draw_id;
} MsysTerrainVertex20;

_Static_assert(sizeof(MsysTerrainVertex20) == 20u, "MsysTerrainVertex20 must stay 20 bytes");
_Static_assert(offsetof(MsysTerrainVertex20, pos_x) == 0u, "tv20 pos_x offset");
_Static_assert(offsetof(MsysTerrainVertex20, pos_y) == 2u, "tv20 pos_y offset");
_Static_assert(offsetof(MsysTerrainVertex20, pos_z) == 4u, "tv20 pos_z offset");
_Static_assert(offsetof(MsysTerrainVertex20, pos_pad) == 6u, "tv20 pos_pad offset");
_Static_assert(offsetof(MsysTerrainVertex20, color_abgr8) == 8u, "tv20 color_abgr8 offset");
_Static_assert(offsetof(MsysTerrainVertex20, uv_u) == 12u, "tv20 uv_u offset");
_Static_assert(offsetof(MsysTerrainVertex20, uv_v) == 14u, "tv20 uv_v offset");
_Static_assert(offsetof(MsysTerrainVertex20, light_block) == 16u, "tv20 light_block offset");
_Static_assert(offsetof(MsysTerrainVertex20, light_sky) == 17u, "tv20 light_sky offset");
_Static_assert(offsetof(MsysTerrainVertex20, material_bits) == 18u, "tv20 material_bits offset");
_Static_assert(offsetof(MsysTerrainVertex20, chunk_draw_id) == 19u, "tv20 chunk_draw_id offset");

uint32_t msys_gl_create_terrain_vertex20_vao(uint32_t vbo, uint32_t ebo) {
    if (!g_gl.ready || vbo == 0u || ebo == 0u || !g_gl.GetError || !g_gl.GenVertexArrays ||
        !g_gl.DeleteVertexArrays || !g_gl.BindVertexArray || !g_gl.BindBuffer ||
        !g_gl.EnableVertexAttribArray || !g_gl.VertexAttribPointer ||
        !g_gl.VertexAttribIPointer) {
        return 0u;
    }
    GLuint vao = 0u;
    g_gl.GenVertexArrays(1, &vao);
    if (vao == 0u) return 0u;

    GLuint prev_vao = msys_cache_peek_u32(
        MSYS_GLC_VAO, GL_VERTEX_ARRAY_BINDING, &g_gl_cache.vao
    );
    if (prev_vao == vao) prev_vao = 0u;
    GLuint prev_vbo = msys_cache_peek_u32(
        MSYS_GLC_ARRAY_BUF, GL_ARRAY_BUFFER_BINDING, &g_gl_cache.array_buf
    );
    GLuint prev_ebo = 0u;
    int have_prev_ebo = (prev_vao != 0u || !g_gl.is_core_profile) ? 1 : 0;
    if (have_prev_ebo) {
        prev_ebo = msys_cache_peek_u32(
            MSYS_GLC_ELEMENT_BUF, GL_ELEMENT_ARRAY_BUFFER_BINDING, &g_gl_cache.element_buf
        );
    }

    int vao_changed = 1;
    int vbo_changed = 0;
    GLenum err = GL_NO_ERROR;

    msys_drain_errors();
    g_gl.BindVertexArray(vao);
    err = msys_gl_take_error();
    if (err == GL_NO_ERROR) {
        g_gl.BindBuffer(GL_ELEMENT_ARRAY_BUFFER, (GLuint)ebo);
        err = msys_gl_take_error();
    }
    if (err == GL_NO_ERROR) {
        g_gl.BindBuffer(GL_ARRAY_BUFFER, (GLuint)vbo);
        vbo_changed = ((GLuint)vbo != prev_vbo) ? 1 : 0;
        err = msys_gl_take_error();
    }
    if (err == GL_NO_ERROR) {
        /* 20-byte TerrainVertex20 layout (divisor 0, VSH_TERRAIN_MDI_430 / 410):
         * loc 0: uvec4 aPos   (integer u16x4)    at offset 0
         * loc 1: vec4  aColor (normalized u8x4)  at offset 8 (ABGR8 -> RGBA)
         * loc 2: vec2  aUv0   (normalized u16x2) at offset 12
         * loc 3: uvec4 aMeta  (integer u8x4)     at offset 16 (blk, sky, mat, draw_id) */
        g_gl.EnableVertexAttribArray(0);
        g_gl.VertexAttribIPointer(0, 4, GL_UNSIGNED_SHORT, 20, (const void *)(uintptr_t)0);

        g_gl.EnableVertexAttribArray(1);
        g_gl.VertexAttribPointer(1, 4, GL_UNSIGNED_BYTE, GL_TRUE, 20, (const void *)(uintptr_t)8);

        g_gl.EnableVertexAttribArray(2);
        g_gl.VertexAttribPointer(2, 2, GL_UNSIGNED_SHORT, GL_TRUE, 20, (const void *)(uintptr_t)12);

        g_gl.EnableVertexAttribArray(3);
        g_gl.VertexAttribIPointer(3, 4, GL_UNSIGNED_BYTE, 20, (const void *)(uintptr_t)16);

        if (g_gl.VertexAttribDivisor) {
            g_gl.VertexAttribDivisor(0, 0);
            g_gl.VertexAttribDivisor(1, 0);
            g_gl.VertexAttribDivisor(2, 0);
            g_gl.VertexAttribDivisor(3, 0);
        }
        err = msys_gl_take_error();
    }

    if (prev_vao != 0u && g_gl.IsVertexArray && !g_gl.IsVertexArray(prev_vao)) {
        prev_vao = 0u;
        have_prev_ebo = g_gl.is_core_profile ? 0 : 1;
        prev_ebo = 0u;
    }
    if (vao_changed) {
        g_gl.BindVertexArray(prev_vao);
    }
    if (vbo_changed) {
        g_gl.BindBuffer(GL_ARRAY_BUFFER, prev_vbo);
    }
    if (have_prev_ebo) {
        g_gl.BindBuffer(GL_ELEMENT_ARRAY_BUFFER, prev_ebo);
    }
    if (err != GL_NO_ERROR) {
        msys_gl_delete_vao((uint32_t)vao);
        return 0u;
    }
    msys_owned_vao_register(vao, (GLuint)ebo);
    return (uint32_t)vao;
}

// Attaches (vbo != 0) or detaches (vbo == 0) a separate packed u16 mc_Entity
// sidecar VBO at generic vertex attribute location 5 on `vao`, leaving the
// 20-byte TerrainVertex20 stream and its offset-6 pos_pad/chunk_id untouched.
// Uses float-converting glVertexAttribPointer (GL_FALSE) so shaderpacks reading
// `layout(location = 5) in vec4 mc_Entity` observe vec4(float(id), 0, 0, 1).
// Returns 1 on success, or 0 if GL is unavailable, vao is 0, or a GL error occurred.
int32_t msys_gl_bind_terrain_entity_vbo(uint32_t vao, uint32_t vbo) {
    if (!g_gl.ready || vao == 0u || !g_gl.GetError || !g_gl.BindVertexArray) {
        return 0;
    }
    if (vbo != 0u) {
        if (!g_gl.BindBuffer || !g_gl.EnableVertexAttribArray || !g_gl.VertexAttribPointer) {
            return 0;
        }
    } else if (!g_gl.DisableVertexAttribArray) {
        return 0;
    }

    GLuint prev_vao = msys_cache_peek_u32(
        MSYS_GLC_VAO, GL_VERTEX_ARRAY_BINDING, &g_gl_cache.vao
    );
    GLuint prev_vbo = 0u;
    if (vbo != 0u) {
        prev_vbo = msys_cache_peek_u32(
            MSYS_GLC_ARRAY_BUF, GL_ARRAY_BUFFER_BINDING, &g_gl_cache.array_buf
        );
    }

    int vao_changed = 0;
    int vbo_changed = 0;
    GLenum err = GL_NO_ERROR;

    msys_drain_errors();
    if ((GLuint)vao != prev_vao) {
        g_gl.BindVertexArray((GLuint)vao);
        vao_changed = 1;
        err = msys_gl_take_error();
    }
    if (err == GL_NO_ERROR && vbo != 0u) {
        g_gl.BindBuffer(GL_ARRAY_BUFFER, (GLuint)vbo);
        vbo_changed = ((GLuint)vbo != prev_vbo) ? 1 : 0;
        err = msys_gl_take_error();
        if (err == GL_NO_ERROR) {
            g_gl.EnableVertexAttribArray(5);
            g_gl.VertexAttribPointer(5, 1, GL_UNSIGNED_SHORT, GL_FALSE, 2, (const void *)(uintptr_t)0);
            if (g_gl.VertexAttribDivisor) {
                g_gl.VertexAttribDivisor(5, 0);
            }
            err = msys_gl_take_error();
        }
    } else if (err == GL_NO_ERROR) {
        g_gl.DisableVertexAttribArray(5);
        err = msys_gl_take_error();
    }

    if (vao_changed) {
        g_gl.BindVertexArray(prev_vao);
    }
    if (vbo_changed) {
        g_gl.BindBuffer(GL_ARRAY_BUFFER, prev_vbo);
    }
    if (err != GL_NO_ERROR) {
        msys_drain_errors();
        return 0;
    }
    return 1;
}

void msys_gl_draw_chunk_quads(
    uint32_t prog, uint32_t vao, uint32_t quad_count,
    uint32_t ubo_buf, uint32_t atlas_tex,
    float origin_x, float origin_y, float origin_z,
    uint32_t pass
) {
    if (!g_gl.ready || prog == 0 || vao == 0 || quad_count == 0 || pass > 2u) return;
    if (!g_gl.BindVertexArray || !g_gl.DrawArraysInstanced) return;
    if (g_state_depth >= MSYS_GL_STATE_MAX_DEPTH || g_state_overflow > 0) return;
    uint32_t draw_count = quad_count > (uint32_t)INT32_MAX ? (uint32_t)INT32_MAX : quad_count;

    msys_gl_save_state();

    msys_cache_set_cap(GL_DEPTH_TEST, GL_TRUE);
    msys_cache_depth_func(GL_LEQUAL);
    msys_cache_set_cap(GL_CULL_FACE, GL_TRUE);
    if (pass == 2u) {
        msys_cache_depth_mask(GL_FALSE);
        msys_cache_set_cap(GL_BLEND, GL_TRUE);
        msys_cache_blend_eq_separate(GL_FUNC_ADD, GL_FUNC_ADD);
        msys_cache_blend_func(GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA);
    } else {
        msys_cache_depth_mask(GL_TRUE);
        msys_cache_set_cap(GL_BLEND, GL_FALSE);
    }

    if (ubo_buf != 0u) {
        msys_gl_bind_ubo_base(7u, ubo_buf, 0u, 0u);
    }

    msys_gl_bind_tex_unit(0u, atlas_tex);

    msys_cache_use_program((GLuint)prog);
    GLint loc_origin = msys_uniform_loc(prog, (const uint8_t *)"uChunkOrigin", 12u);
    if (loc_origin >= 0) {
        if (g_gl.Uniform4f) {
            g_gl.Uniform4f(loc_origin, origin_x, origin_y, origin_z, 0.0f);
        } else if (g_gl.ProgramUniform4f) {
            g_gl.ProgramUniform4f(prog, loc_origin, origin_x, origin_y, origin_z, 0.0f);
        }
    }
    GLint loc_pass = msys_uniform_loc(prog, (const uint8_t *)"uChunkPass", 10u);
    if (loc_pass >= 0) {
        if (g_gl.Uniform1i) {
            g_gl.Uniform1i(loc_pass, (GLint)pass);
        } else if (g_gl.ProgramUniform1i) {
            g_gl.ProgramUniform1i(prog, loc_pass, (GLint)pass);
        }
    }

    msys_cache_bind_vao((GLuint)vao);
    msys_state_apply_baseline_if_pending();
    g_gl.DrawArraysInstanced(GL_TRIANGLE_STRIP, 0, 4, (GLsizei)draw_count);

    msys_gl_restore_state();
}

static int msys_gl_has_full_sync(void) {
    return g_gl.FenceSync != NULL && g_gl.ClientWaitSync != NULL && g_gl.DeleteSync != NULL;
}

static int msys_gl_has_pbo_procs(void) {
    return g_gl.BindFramebuffer != NULL && g_gl.ReadPixels != NULL &&
           g_gl.GenBuffers != NULL && g_gl.DeleteBuffers != NULL &&
           g_gl.BindBuffer != NULL && g_gl.BufferData != NULL &&
           g_gl.MapBufferRange != NULL && g_gl.UnmapBuffer != NULL &&
           g_gl.GetError != NULL && g_gl.GetIntegerv != NULL &&
           g_gl.Flush != NULL && msys_gl_has_full_sync();
}

static int msys_temp_bind_read_fbo(GLuint fbo, GLuint *prev_out, int *changed_out) {
    *prev_out = 0u;
    *changed_out = 0;
    if (!g_gl.BindFramebuffer || !g_gl.GetIntegerv || !g_gl.GetError) return 0;
    GLint prev_i = 0;
    g_gl.GetIntegerv(GL_READ_FRAMEBUFFER_BINDING, &prev_i);
    GLuint prev = msys_u32_id(prev_i);
    if (prev == fbo) {
        *prev_out = prev;
        return 1;
    }
    msys_drain_errors();
    g_gl.BindFramebuffer(GL_READ_FRAMEBUFFER, fbo);
    if (msys_gl_take_error() != GL_NO_ERROR) return 0;
    GLint cur_i = 0;
    g_gl.GetIntegerv(GL_READ_FRAMEBUFFER_BINDING, &cur_i);
    if (msys_u32_id(cur_i) != fbo) return 0;
    *prev_out = prev;
    *changed_out = 1;
    return 1;
}

int32_t msys_gl_pbo_begin_read(uint32_t pbo, int32_t x, int32_t y, int32_t w, int32_t h) {
    if (!g_gl.ready || pbo == 0u || w <= 0 || h <= 0) return -1;
    if (!g_gl.BindBuffer || !g_gl.ReadPixels || !g_gl.GetError || !g_gl.GetIntegerv) return -1;
    uint64_t need64 = (uint64_t)w * (uint64_t)h * 4u;
    if (need64 > (uint64_t)INT32_MAX || need64 > (uint64_t)PTRDIFF_MAX) return -1;

    MsysPackState ps;
    msys_pack_save_reset(&ps);
    GLuint prev_pbo = 0u;
    int pbo_changed = 0;
    if (!msys_temp_bind_buf(
            GL_PIXEL_PACK_BUFFER, GL_PIXEL_PACK_BUFFER_BINDING,
            (GLuint)pbo, &prev_pbo, &pbo_changed
        )) {
        msys_pack_restore_modes(&ps);
        return -1;
    }
    msys_drain_errors();
    g_gl.ReadPixels((GLint)x, (GLint)y, (GLsizei)w, (GLsizei)h, GL_RGBA, GL_UNSIGNED_BYTE, (void *)0);
    GLenum err = msys_gl_take_error();
    msys_pack_restore_modes(&ps);
    if (pbo_changed) {
        g_gl.BindBuffer(GL_PIXEL_PACK_BUFFER, prev_pbo);
    }
    return err == GL_NO_ERROR ? 0 : -1;
}

int32_t msys_gl_pbo_map_read(uint32_t pbo, uint8_t *dst_ptr, size_t dst_len) {
    if (!g_gl.ready || pbo == 0u || !dst_ptr || dst_len == 0u) return -1;
    if (dst_len > (size_t)INT32_MAX || dst_len > (size_t)PTRDIFF_MAX) return -1;
    if (!g_gl.BindBuffer || !g_gl.MapBufferRange || !g_gl.UnmapBuffer ||
        !g_gl.GetError || !g_gl.GetIntegerv) {
        return -1;
    }

    GLuint prev_pbo = 0u;
    int pbo_changed = 0;
    if (!msys_temp_bind_buf(
            GL_PIXEL_PACK_BUFFER, GL_PIXEL_PACK_BUFFER_BINDING,
            (GLuint)pbo, &prev_pbo, &pbo_changed
        )) {
        return -1;
    }
    const void *mapped = g_gl.MapBufferRange(
        GL_PIXEL_PACK_BUFFER, (GLintptr)0, (GLsizeiptr)dst_len, GL_MAP_READ_BIT
    );
    if (!mapped) {
        if (pbo_changed) g_gl.BindBuffer(GL_PIXEL_PACK_BUFFER, prev_pbo);
        return -1;
    }
    memcpy(dst_ptr, mapped, dst_len);
    GLboolean unmap_ok = g_gl.UnmapBuffer(GL_PIXEL_PACK_BUFFER);
    if (pbo_changed) g_gl.BindBuffer(GL_PIXEL_PACK_BUFFER, prev_pbo);
    return unmap_ok != GL_FALSE ? (int32_t)dst_len : -1;
}

int32_t msys_gl_read_pixels_sync(
    uint32_t fbo, int32_t x, int32_t y, int32_t w, int32_t h,
    uint8_t *out, size_t out_len
) {
    if (!g_gl.ready || !out || w <= 0 || h <= 0) return -1;
    if (!g_gl.BindFramebuffer || !g_gl.ReadPixels || !g_gl.GetError || !g_gl.GetIntegerv) {
        return -1;
    }
    uint64_t need64 = (uint64_t)w * (uint64_t)h * 4u;
    if (need64 > (uint64_t)INT32_MAX || need64 > (uint64_t)out_len) return -1;

    MsysPackState ps;
    msys_pack_save_reset(&ps);
    GLuint prev_read = 0u;
    int fbo_changed = 0;
    if (!msys_temp_bind_read_fbo((GLuint)fbo, &prev_read, &fbo_changed)) {
        msys_pack_restore_modes(&ps);
        return -1;
    }

    GLuint prev_pbo = 0u;
    int pbo_changed = 0;
    if (g_gl.BindBuffer) {
        if (!msys_temp_bind_buf(
                GL_PIXEL_PACK_BUFFER, GL_PIXEL_PACK_BUFFER_BINDING,
                0u, &prev_pbo, &pbo_changed
            )) {
            msys_pack_restore_modes(&ps);
            if (fbo_changed) g_gl.BindFramebuffer(GL_READ_FRAMEBUFFER, prev_read);
            return -1;
        }
    } else if (ps.pbo != 0) {
        msys_pack_restore_modes(&ps);
        if (fbo_changed) g_gl.BindFramebuffer(GL_READ_FRAMEBUFFER, prev_read);
        return -1;
    }

    msys_drain_errors();
    g_gl.ReadPixels((GLint)x, (GLint)y, (GLsizei)w, (GLsizei)h, GL_RGBA, GL_UNSIGNED_BYTE, out);
    GLenum err = msys_gl_take_error();

    msys_pack_restore_modes(&ps);
    if (pbo_changed) g_gl.BindBuffer(GL_PIXEL_PACK_BUFFER, prev_pbo);
    if (fbo_changed) g_gl.BindFramebuffer(GL_READ_FRAMEBUFFER, prev_read);
    return err == GL_NO_ERROR ? (int32_t)need64 : -1;
}

static MsysPboReadRing *msys_pbo_pool_lookup(uint64_t handle) {
    if (!g_gl.ready || handle == 0u) return NULL;
    uint32_t ctx = (uint32_t)(handle >> 32);
    uint32_t rgen = (uint32_t)((handle >> 8) & 0x00FFFFFFu);
    uint32_t idx = (uint32_t)(handle & 0xFFu);
    if (ctx != g_gl_ctx_gen || rgen == 0u || idx >= MSYS_GL_POOL_PBO_RINGS) return NULL;
    MsysPboReadRing *r = &g_pool_pbo_rings[idx];
    if (!r->in_use || r->ctx_gen != g_gl_ctx_gen || r->ring_gen != rgen) return NULL;
    return r;
}

/* Allocates an independent 2-slot asynchronous PBO readback ring owned by the
 * caller for the current GL context generation. Returns a non-zero handle, or
 * 0 if GL/sync procs are unavailable or the pool is full. */
uint64_t msys_gl_pbo_ring_create(void) {
    if (!g_gl.ready || !msys_gl_has_pbo_procs()) return 0u;
    for (uint32_t i = 0u; i < MSYS_GL_POOL_PBO_RINGS; i++) {
        MsysPboReadRing *r = &g_pool_pbo_rings[i];
        if (!r->in_use) {
            uint32_t rgen = msys_next_ring_gen(r->ring_gen);
            memset(r, 0, sizeof(*r));
            r->in_use = 1;
            r->ring_gen = rgen;
            r->ctx_gen = g_gl_ctx_gen;
            r->stream_gen = 1u;
            return ((uint64_t)g_gl_ctx_gen << 32) | ((uint64_t)rgen << 8) | (uint64_t)i;
        }
    }
    return 0u;
}

/* Destroys a PBO readback ring handle on the owning GL context, deleting its
 * pending fences and PBO buffers and invalidating the handle. */
void msys_gl_pbo_ring_destroy(uint64_t handle) {
    MsysPboReadRing *r = msys_pbo_pool_lookup(handle);
    if (!r) return;
    r->ring_gen = msys_next_ring_gen(r->ring_gen);
    msys_pbo_ring_clear(r, 1);
}

/* Retires and discards all in-flight readbacks on a PBO ring without freeing
 * its backing PBO storage (for example on resize or recording restart). */
void msys_gl_pbo_ring_reset(uint64_t handle) {
    MsysPboReadRing *r = msys_pbo_pool_lookup(handle);
    if (!r) return;
    msys_pbo_ring_retire_in_flight(r, 1);
    r->last_w = 0;
    r->last_h = 0;
}

static int32_t msys_pbo_ring_enqueue_impl(
    MsysPboReadRing *r, uint32_t fbo, int32_t x, int32_t y, int32_t w, int32_t h
) {
    if (!r || !g_gl.ready || !msys_gl_has_pbo_procs() || w <= 0 || h <= 0) return -1;
    uint64_t need64 = (uint64_t)w * (uint64_t)h * 4u;
    if (need64 > (uint64_t)INT32_MAX || need64 > (uint64_t)PTRDIFF_MAX) return -1;

    int w_idx = r->write_idx & 1;
    if (r->in_flight[w_idx]) return 0;

    if (r->pbo[w_idx] == 0u || r->cap[w_idx] < need64) {
        GLuint buf = r->pbo[w_idx];
        int created = 0;
        if (buf == 0u) {
            g_gl.GenBuffers(1, &buf);
            if (buf == 0u) return -1;
            msys_stream_buf_untrack(buf);
            created = 1;
        }
        GLuint prev_pbo = 0u;
        int pbo_changed = 0;
        if (!msys_temp_bind_buf(
                GL_PIXEL_PACK_BUFFER, GL_PIXEL_PACK_BUFFER_BINDING,
                buf, &prev_pbo, &pbo_changed
            )) {
            if (created) g_gl.DeleteBuffers(1, &buf);
            return -1;
        }
        msys_drain_errors();
        g_gl.BufferData(GL_PIXEL_PACK_BUFFER, (GLsizeiptr)need64, NULL, GL_STREAM_READ);
        GLenum err = msys_gl_take_error();
        if (pbo_changed) g_gl.BindBuffer(GL_PIXEL_PACK_BUFFER, prev_pbo);
        if (err != GL_NO_ERROR) {
            if (created) {
                g_gl.DeleteBuffers(1, &buf);
            } else {
                r->cap[w_idx] = 0u;
            }
            return -1;
        }
        r->pbo[w_idx] = buf;
        r->cap[w_idx] = need64;
    }

    GLuint prev_read = 0u;
    int fbo_changed = 0;
    if (!msys_temp_bind_read_fbo((GLuint)fbo, &prev_read, &fbo_changed)) {
        return -1;
    }
    int32_t rc = msys_gl_pbo_begin_read(r->pbo[w_idx], x, y, w, h);
    if (fbo_changed) g_gl.BindFramebuffer(GL_READ_FRAMEBUFFER, prev_read);
    if (rc != 0) return -1;

    uint64_t fence = msys_gl_fence_create();
    if (fence == 0u) return -1;
    g_gl.Flush();

    r->fence[w_idx] = fence;
    r->pending_fbo[w_idx] = fbo;
    r->pending_x[w_idx] = x;
    r->pending_y[w_idx] = y;
    r->pending_w[w_idx] = w;
    r->pending_h[w_idx] = h;
    r->pending_bytes[w_idx] = need64;
    r->pending_gen[w_idx] = r->stream_gen;
    r->in_flight[w_idx] = 1;
    r->write_idx = w_idx ^ 1;
    return 1;
}

static int32_t msys_pbo_ring_poll_impl(
    MsysPboReadRing *r, uint32_t fbo, int32_t x, int32_t y, int32_t w, int32_t h,
    uint8_t *out, size_t out_len
) {
    if (!r || !g_gl.ready || !msys_gl_has_pbo_procs() || !out || w <= 0 || h <= 0) return -1;
    uint64_t need64 = (uint64_t)w * (uint64_t)h * 4u;
    if (need64 > (uint64_t)INT32_MAX || need64 > (uint64_t)PTRDIFF_MAX ||
        need64 > (uint64_t)out_len) {
        return -1;
    }

    for (int step = 0; step < 2; step++) {
        int r_idx = r->read_idx & 1;
        if (!r->in_flight[r_idx]) return 0;

        uint64_t fence = r->fence[r_idx];
        if (fence == 0u) {
            r->in_flight[r_idx] = 0;
            r->read_idx = r_idx ^ 1;
            return -1;
        }
        int32_t wr = msys_gl_fence_wait(fence, 0u);
        if (wr == 0) return 0;

        msys_gl_fence_delete(fence);
        r->fence[r_idx] = 0u;
        if (wr < 0) {
            r->in_flight[r_idx] = 0;
            r->read_idx = r_idx ^ 1;
            return -1;
        }

        int match = (r->pending_fbo[r_idx] == fbo &&
                     r->pending_x[r_idx] == x &&
                     r->pending_y[r_idx] == y &&
                     r->pending_w[r_idx] == w &&
                     r->pending_h[r_idx] == h &&
                     r->pending_bytes[r_idx] == need64 &&
                     r->pending_gen[r_idx] == r->stream_gen);
        GLuint pbo = r->pbo[r_idx];
        r->in_flight[r_idx] = 0;
        r->read_idx = r_idx ^ 1;
        if (match) {
            return msys_gl_pbo_map_read(pbo, out, (size_t)need64);
        }
    }
    return 0;
}

/* Queues one asynchronous RGBA8 readback into ring handle.
 * Returns 1 if queued, 0 if both slots are already in flight, -1 on error. */
int32_t msys_gl_pbo_ring_enqueue(
    uint64_t handle, uint32_t fbo, int32_t x, int32_t y, int32_t w, int32_t h
) {
    MsysPboReadRing *r = msys_pbo_pool_lookup(handle);
    if (!r) return -1;
    if (r->last_w != w || r->last_h != h ||
        r->key_fbo != fbo || r->key_x != x || r->key_y != y) {
        r->key_fbo = fbo;
        r->key_x = x;
        r->key_y = y;
        r->last_w = w;
        r->last_h = h;
    }
    return msys_pbo_ring_enqueue_impl(r, fbo, x, y, w, h);
}

/* Non-blocking poll of the oldest completed readback in ring handle.
 * Returns bytes copied (> 0), 0 if empty/pending, or -1 on error/wait fail. */
int32_t msys_gl_pbo_ring_poll(
    uint64_t handle, uint32_t fbo, int32_t x, int32_t y, int32_t w, int32_t h,
    uint8_t *out, size_t out_len
) {
    MsysPboReadRing *r = msys_pbo_pool_lookup(handle);
    if (!r) return -1;
    return msys_pbo_ring_poll_impl(r, fbo, x, y, w, h, out, out_len);
}

static int32_t msys_pbo_ring_step_rgba8(
    MsysPboReadRing *r, uint32_t fbo, int32_t x, int32_t y, int32_t w, int32_t h,
    uint8_t *out, size_t out_len
) {
    if (!r || !g_gl.ready || !msys_gl_has_pbo_procs() || !out || w <= 0 || h <= 0) return -1;
    uint64_t need64 = (uint64_t)w * (uint64_t)h * 4u;
    if (need64 > (uint64_t)INT32_MAX || need64 > (uint64_t)PTRDIFF_MAX ||
        need64 > (uint64_t)out_len) {
        return -1;
    }

    if (r->key_fbo != fbo || r->key_x != x || r->key_y != y ||
        r->last_w != w || r->last_h != h) {
        /* Retire in-flight work on any FBO, origin, or size change so a resize
         * away and back can never return a pre-resize frame. */
        msys_pbo_ring_retire_in_flight(r, 1);
        r->key_fbo = fbo;
        r->key_x = x;
        r->key_y = y;
        r->last_w = w;
        r->last_h = h;
    }

    int32_t got = msys_pbo_ring_poll_impl(r, fbo, x, y, w, h, out, out_len);
    if (got < 0) return -1;

    int32_t enq = msys_pbo_ring_enqueue_impl(r, fbo, x, y, w, h);
    if (enq < 0) return -1;
    return got;
}

/* Combined poll-then-enqueue step on a dedicated caller-owned PBO ring. */
int32_t msys_gl_pbo_ring_read_rgba8(
    uint64_t handle, uint32_t fbo, int32_t x, int32_t y, int32_t w, int32_t h,
    uint8_t *out, size_t out_len
) {
    MsysPboReadRing *r = msys_pbo_pool_lookup(handle);
    if (!r) return -1;
    return msys_pbo_ring_step_rgba8(r, fbo, x, y, w, h, out, out_len);
}

static MsysPboReadRing *msys_pbo_default_ring_for(uint32_t fbo, int32_t x, int32_t y) {
    uint32_t lru_idx = 0u;
    uint64_t lru_seq = UINT64_MAX;
    for (uint32_t i = 0u; i < MSYS_GL_DEFAULT_PBO_RINGS; i++) {
        MsysPboReadRing *r = &g_default_pbo_rings[i];
        if (r->in_use && r->ctx_gen == g_gl_ctx_gen &&
            r->key_fbo == fbo && r->key_x == x && r->key_y == y) {
            r->last_used_seq = ++g_pbo_lru_seq;
            return r;
        }
        if (!r->in_use) {
            lru_idx = i;
            lru_seq = 0u;
        } else if (r->last_used_seq < lru_seq) {
            lru_seq = r->last_used_seq;
            lru_idx = i;
        }
    }
    MsysPboReadRing *dst = &g_default_pbo_rings[lru_idx];
    if (dst->in_use) {
        msys_pbo_ring_retire_in_flight(dst, 1);
    } else {
        dst->in_use = 1;
        dst->stream_gen = 1u;
    }
    dst->ctx_gen = g_gl_ctx_gen;
    dst->key_fbo = fbo;
    dst->key_x = x;
    dst->key_y = y;
    dst->last_w = 0;
    dst->last_h = 0;
    dst->last_used_seq = ++g_pbo_lru_seq;
    return dst;
}

int32_t msys_gl_read_pbo_rgba8(
    uint32_t fbo, int32_t x, int32_t y, int32_t w, int32_t h,
    uint8_t *out, size_t out_len
) {
    if (!g_gl.ready || !msys_gl_has_pbo_procs() || !out || w <= 0 || h <= 0) return -1;
    uint64_t need64 = (uint64_t)w * (uint64_t)h * 4u;
    if (need64 > (uint64_t)INT32_MAX || need64 > (uint64_t)PTRDIFF_MAX ||
        need64 > (uint64_t)out_len) {
        return -1;
    }
    MsysPboReadRing *r = msys_pbo_default_ring_for(fbo, x, y);
    return msys_pbo_ring_step_rgba8(r, fbo, x, y, w, h, out, out_len);
}

void msys_gl_clear_color(float r, float g, float b, float a) {
    if (!g_gl.ready || !g_gl.ClearColor || !g_gl.Clear) return;
    int restore_rd = msys_rasterizer_discard_begin();
    /* Color clears ignore blending, depth test/mask, culling, and alpha test.
     * Clear only pending scissor, sRGB, and color-mask baseline slots so
     * baseline_pending stays armed for later draws and distinct host state on
     * draw buffers 1+ survives even before an MRT framebuffer is created. */
    if (g_state_depth > 0 && g_state_overflow == 0) {
        const MsysGlState *st = msys_state_at(g_state_depth - 1);
        if (st->baseline_pending != 0u) {
            if ((st->saved_mask & MSYS_GLS_SCISSOR_TEST) == 0ull) {
                msys_cache_set_cap(GL_SCISSOR_TEST, GL_FALSE);
            }
            if ((st->saved_mask & MSYS_GLS_SRGB) == 0ull) {
                msys_cache_set_cap(GL_FRAMEBUFFER_SRGB, GL_FALSE);
            }
            if ((st->saved_mask & MSYS_GLS_COLOR_MASK) == 0ull) {
                if (g_gl.draw_buffer_count > 1 && msys_has_indexed_color_mask()) {
                    msys_cache_color_mask_true_scoped();
                } else {
                    msys_cache_color_mask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
                }
            }
        }
    }
    const int fast_clear = (g_host_gl_shadow != NULL &&
        g_host_gl_shadow->magic == MSYS_HOST_GL_SHADOW_MAGIC &&
        (g_host_gl_shadow->valid_flags & MSYS_HGL_FAST_CLEAR) != 0u);
    if (fast_clear) {
        g_gl.ClearColor(r, g, b, a);
        g_gl.Clear(GL_COLOR_BUFFER_BIT);
    } else {
        GLfloat prev[4] = { 0.0f, 0.0f, 0.0f, 0.0f };
        if (g_gl.GetFloatv) g_gl.GetFloatv(GL_COLOR_CLEAR_VALUE, prev);
        g_gl.ClearColor(r, g, b, a);
        g_gl.Clear(GL_COLOR_BUFFER_BIT);
        g_gl.ClearColor(prev[0], prev[1], prev[2], prev[3]);
    }
    msys_rasterizer_discard_end(restore_rd);
}

void msys_gl_clear_depth(float depth) {
    if (!g_gl.ready || !g_gl.ClearDepth || !g_gl.Clear) return;
    /* Depth-only clears do not depend on blending, color masks, culling,
     * depth test, alpha test, or sRGB. Only clear a pending scissor baseline
     * so we avoid clobbering unsaved indexed draw-buffer state on host entry. */
    if (g_state_depth > 0 && g_state_overflow == 0) {
        const MsysGlState *st = msys_state_at(g_state_depth - 1);
        if (st->baseline_pending != 0u && (st->saved_mask & MSYS_GLS_SCISSOR_TEST) == 0ull) {
            msys_cache_set_cap(GL_SCISSOR_TEST, GL_FALSE);
        }
    }
    int restore_rd = msys_rasterizer_discard_begin();
    int active = msys_cache_active();
    GLboolean prev_mask = GL_TRUE;
    int has_prev_mask = 0;
    if (active && (g_gl_cache.valid_mask & MSYS_GLC_DEPTH_MASK) != 0u) {
        prev_mask = g_gl_cache.depth_mask;
        has_prev_mask = 1;
    } else if (g_gl.GetBooleanv) {
        g_gl.GetBooleanv(GL_DEPTH_WRITEMASK, &prev_mask);
        has_prev_mask = 1;
        if (active) {
            g_gl_cache.depth_mask = prev_mask ? GL_TRUE : GL_FALSE;
            g_gl_cache.valid_mask |= MSYS_GLC_DEPTH_MASK;
        }
    }
    const int fast_clear = (g_host_gl_shadow != NULL &&
        g_host_gl_shadow->magic == MSYS_HOST_GL_SHADOW_MAGIC &&
        (g_host_gl_shadow->valid_flags & MSYS_HGL_FAST_CLEAR) != 0u);
    GLdouble prev_depth = 1.0;
    int has_prev_depth = 0;
    if (fast_clear) {
        has_prev_depth = (depth != 1.0f) ? 1 : 0;
    } else if (g_gl.GetDoublev) {
        g_gl.GetDoublev(GL_DEPTH_CLEAR_VALUE, &prev_depth);
        has_prev_depth = 1;
    } else if (g_gl.GetFloatv) {
        GLfloat prev_f = 1.0f;
        g_gl.GetFloatv(GL_DEPTH_CLEAR_VALUE, &prev_f);
        prev_depth = (GLdouble)prev_f;
        has_prev_depth = 1;
    }
    if (g_gl.DepthMask && (!has_prev_mask || !prev_mask)) {
        g_gl.DepthMask(GL_TRUE);
        if (!has_prev_mask) {
            g_gl_cache.valid_mask &= ~MSYS_GLC_DEPTH_MASK;
            msys_state_mark_dirty(MSYS_GLS_DEPTH_MASK);
        }
    }
    g_gl.ClearDepth((GLdouble)depth);
    g_gl.Clear(GL_DEPTH_BUFFER_BIT);
    if (has_prev_depth) {
        g_gl.ClearDepth(prev_depth);
    }
    if (g_gl.DepthMask && has_prev_mask && !prev_mask) {
        g_gl.DepthMask(GL_FALSE);
    }
    msys_rasterizer_discard_end(restore_rd);
}

void msys_gl_timer_begin(void) {
    if (!g_gl.ready || g_gl.timer_active) return;
    if (!g_gl.GenQueries || !g_gl.BeginQuery || !g_gl.EndQuery || !g_gl.GetQueryObjectui64v) return;
    if (!g_gl.timer_ready) {
        g_gl.timer_q[0] = 0;
        g_gl.timer_q[1] = 0;
        g_gl.GenQueries(2, g_gl.timer_q);
        g_gl.timer_ready = (g_gl.timer_q[0] != 0 && g_gl.timer_q[1] != 0);
        if (!g_gl.timer_ready) {
            if (g_gl.DeleteQueries) {
                for (int qi = 0; qi < 2; qi++) {
                    if (g_gl.timer_q[qi] != 0u) g_gl.DeleteQueries(1, &g_gl.timer_q[qi]);
                }
            }
            g_gl.timer_q[0] = 0;
            g_gl.timer_q[1] = 0;
            return;
        }
    }
    g_gl.BeginQuery(GL_TIME_ELAPSED, g_gl.timer_q[g_gl.timer_idx]);
    g_gl.timer_active = 1;
}

uint64_t msys_gl_timer_end_ns(void) {
    if (!g_gl.ready || !g_gl.timer_active) return g_gl.timer_last_ns;
    g_gl.EndQuery(GL_TIME_ELAPSED);
    g_gl.timer_active = 0;
    int prev = g_gl.timer_idx ^ 1;
    if (g_gl.timer_primed && g_gl.GetQueryObjectuiv) {
        GLuint avail = 0;
        g_gl.GetQueryObjectuiv(g_gl.timer_q[prev], GL_QUERY_RESULT_AVAILABLE, &avail);
        if (avail) {
            GLuint64 ns = 0;
            g_gl.GetQueryObjectui64v(g_gl.timer_q[prev], GL_QUERY_RESULT, &ns);
            g_gl.timer_last_ns = (uint64_t)ns;
        }
    }
    g_gl.timer_idx = prev;
    g_gl.timer_primed = 1;
    return g_gl.timer_last_ns;
}

static int msys_has_draw_indirect_target(void) {
    return g_gl.gl_major >= 4 ||
        g_gl.DrawElementsIndirect != NULL ||
        g_gl.MultiDrawArraysIndirect != NULL ||
        g_gl.MultiDrawElementsIndirect != NULL;
}

static GLenum msys_buffer_binding_pname(GLenum target) {
    switch (target) {
        case GL_ARRAY_BUFFER: return GL_ARRAY_BUFFER_BINDING;
        case GL_ELEMENT_ARRAY_BUFFER: return GL_ELEMENT_ARRAY_BUFFER_BINDING;
        case GL_UNIFORM_BUFFER: return GL_UNIFORM_BUFFER_BINDING;
        case GL_DRAW_INDIRECT_BUFFER: return GL_DRAW_INDIRECT_BUFFER_BINDING;
        case GL_PIXEL_PACK_BUFFER: return GL_PIXEL_PACK_BUFFER_BINDING;
        case GL_PIXEL_UNPACK_BUFFER: return GL_PIXEL_UNPACK_BUFFER_BINDING;
        case GL_COPY_READ_BUFFER: return GL_COPY_READ_BUFFER;
        case GL_COPY_WRITE_BUFFER: return GL_COPY_WRITE_BUFFER;
        case GL_TEXTURE_BUFFER: return GL_TEXTURE_BUFFER_BINDING;
        case GL_TRANSFORM_FEEDBACK_BUFFER: return GL_TRANSFORM_FEEDBACK_BUFFER_BINDING;
        case GL_SHADER_STORAGE_BUFFER: return GL_SHADER_STORAGE_BUFFER_BINDING;
        default: return 0u;
    }
}

static GLuint msys_buffer_save_prev(GLenum target, GLenum pname) {
    switch (target) {
        case GL_ARRAY_BUFFER:
            return msys_cache_peek_u32(MSYS_GLC_ARRAY_BUF, pname, &g_gl_cache.array_buf);
        case GL_ELEMENT_ARRAY_BUFFER:
            return msys_cache_peek_u32(MSYS_GLC_ELEMENT_BUF, pname, &g_gl_cache.element_buf);
        case GL_UNIFORM_BUFFER:
            return msys_cache_peek_u32(MSYS_GLC_UBO_GENERIC, pname, &g_gl_cache.ubo_generic);
        case GL_PIXEL_UNPACK_BUFFER:
            return msys_cache_peek_u32(MSYS_GLC_UNPACK_BUF, pname, &g_gl_cache.unpack_buf);
        case GL_DRAW_INDIRECT_BUFFER:
            return msys_cache_peek_u32(
                MSYS_GLC_DRAW_INDIRECT_BUF, pname, &g_gl_cache.draw_indirect_buf
            );
        case GL_COPY_READ_BUFFER:
            return msys_cache_peek_u32(
                MSYS_GLC_COPY_READ_BUF, pname, &g_gl_cache.copy_read_buf
            );
        case GL_COPY_WRITE_BUFFER:
            return msys_cache_peek_u32(
                MSYS_GLC_COPY_WRITE_BUF, pname, &g_gl_cache.copy_write_buf
            );
        default:
            break;
    }
    GLint prev = 0;
    if (g_gl.GetIntegerv) {
        g_gl.GetIntegerv(pname, &prev);
    }
    return msys_u32_id(prev);
}

static void msys_scoped_bind_buf(
    GLenum target,
    uint64_t cbit,
    GLenum pname,
    GLuint *slot,
    GLuint buf,
    GLuint *prev_out,
    int *restore_out
) {
    *prev_out = 0u;
    *restore_out = 0;
    if (g_state_depth > 0 && g_state_overflow == 0) {
        msys_cache_bind_buffer(target, buf);
        return;
    }
    GLuint prev = msys_cache_peek_u32(cbit, pname, slot);
    *prev_out = prev;
    if (prev != buf) {
        g_gl.BindBuffer(target, buf);
        *restore_out = 1;
    }
}

static void msys_scoped_unbind_buf(GLenum target, GLuint prev, int restore) {
    if (restore) {
        g_gl.BindBuffer(target, prev);
    }
}

static int msys_temp_bind_buf(
    GLenum target, GLenum pname, GLuint buf, GLuint *prev_out, int *changed_out
) {
    *prev_out = 0u;
    *changed_out = 0;
    if (!g_gl.BindBuffer || !g_gl.GetIntegerv || !g_gl.GetError) return 0;
    GLuint prev = msys_buffer_save_prev(target, pname);
    if (prev == buf) {
        *prev_out = prev;
        return 1;
    }
    msys_drain_errors();
    g_gl.BindBuffer(target, buf);
    if (msys_gl_take_error() != GL_NO_ERROR) return 0;
    GLint cur = 0;
    g_gl.GetIntegerv(pname, &cur);
    if (msys_u32_id(cur) != buf) return 0;
    *prev_out = prev;
    *changed_out = 1;
    return 1;
}

static uint64_t msys_index_type_size(uint32_t index_type) {
    switch (index_type) {
        case GL_UNSIGNED_BYTE: return 1u;
        case GL_UNSIGNED_SHORT: return 2u;
        case GL_UNSIGNED_INT: return 4u;
        default: return 0u;
    }
}

uint32_t msys_gl_caps_mask(void) {
    if (!g_gl.ready) return 0u;
    uint32_t mask = 0u;
    if (g_gl.MultiDrawElementsBaseVertex || g_gl.DrawElementsBaseVertex) {
        mask |= MSYS_GL_CAP_MULTI_DRAW_ELEMENTS_BASE_VERTEX;
    }
    if (g_gl.MultiDrawArraysIndirect) {
        mask |= MSYS_GL_CAP_MULTI_DRAW_ARRAYS_INDIRECT;
    }
    if (g_gl.BufferStorage && g_gl.MapBufferRange &&
        g_gl.FlushMappedBufferRange && g_gl.UnmapBuffer) {
        mask |= MSYS_GL_CAP_BUFFER_STORAGE;
    }
    if (g_gl.FenceSync && g_gl.ClientWaitSync && g_gl.DeleteSync) {
        mask |= MSYS_GL_CAP_SYNC_OBJECTS;
    }
    if (g_gl.MultiDrawArrays) {
        mask |= MSYS_GL_CAP_MULTI_DRAW_ARRAYS;
    }
    if (g_gl.DrawArraysInstancedBaseInstance) {
        mask |= MSYS_GL_CAP_BASE_INSTANCE;
    }
    if (g_gl.MapBufferRange && g_gl.FlushMappedBufferRange && g_gl.UnmapBuffer) {
        mask |= MSYS_GL_CAP_MAP_BUFFER_RANGE;
    }
    if (g_gl.DrawElementsIndirect) {
        mask |= MSYS_GL_CAP_DRAW_ELEMENTS_INDIRECT;
    }
    if (g_gl.MultiDrawElementsIndirect) {
        mask |= MSYS_GL_CAP_MULTI_DRAW_ELEMENTS_INDIRECT;
    }
    if (g_gl.TexImage3D && g_gl.TexSubImage3D) {
        mask |= MSYS_GL_CAP_TEXTURE_2D_ARRAY;
    }
    if (g_gl.CopyBufferSubData) {
        mask |= MSYS_GL_CAP_COPY_BUFFER_SUB_DATA;
    }
    if (g_gl.DrawElementsBaseVertex) {
        mask |= MSYS_GL_CAP_DRAW_ELEMENTS_BASE_VERTEX;
    }
    return mask;
}

uint32_t msys_gl_create_indirect_buffer(uint64_t size_bytes) {
    if (!g_gl.ready || size_bytes == 0u || size_bytes > (uint64_t)PTRDIFF_MAX) return 0u;
    if (!g_gl.GenBuffers || !g_gl.BindBuffer || !g_gl.BufferData) return 0u;
    if (!msys_has_draw_indirect_target()) return 0u;
    GLuint buf = 0u;
    g_gl.GenBuffers(1, &buf);
    if (buf == 0u) return 0u;
    GLuint prev = msys_cache_peek_u32(
        MSYS_GLC_DRAW_INDIRECT_BUF, GL_DRAW_INDIRECT_BUFFER_BINDING,
        &g_gl_cache.draw_indirect_buf
    );
    msys_drain_errors();
    if (buf != prev) g_gl.BindBuffer(GL_DRAW_INDIRECT_BUFFER, buf);
    g_gl.BufferData(GL_DRAW_INDIRECT_BUFFER, (GLsizeiptr)size_bytes, NULL, GL_STREAM_DRAW);
    GLenum err = g_gl.GetError ? g_gl.GetError() : GL_NO_ERROR;
    if (buf != prev) g_gl.BindBuffer(GL_DRAW_INDIRECT_BUFFER, prev);
    if (err != GL_NO_ERROR) {
        msys_gl_delete_buffer((uint32_t)buf);
        return 0u;
    }
    msys_stream_buf_track(buf, (GLsizeiptr)size_bytes);
    return buf;
}

void msys_gl_update_indirect_buffer(uint32_t buf, const uint8_t *data, size_t data_len) {
    if (!g_gl.ready || buf == 0u || !data || data_len == 0u) return;
    if (data_len > (size_t)PTRDIFF_MAX) return;
    if (!g_gl.BindBuffer || !g_gl.BufferSubData) return;
    if (!msys_has_draw_indirect_target()) return;
    GLuint prev = 0u;
    int restore = 0;
    msys_scoped_bind_buf(
        GL_DRAW_INDIRECT_BUFFER, MSYS_GLC_DRAW_INDIRECT_BUF,
        GL_DRAW_INDIRECT_BUFFER_BINDING, &g_gl_cache.draw_indirect_buf,
        (GLuint)buf, &prev, &restore
    );
    if (g_gl.BufferData && msys_stream_buf_size((GLuint)buf) > 0) {
        g_gl.BufferData(GL_DRAW_INDIRECT_BUFFER, (GLsizeiptr)data_len, data, GL_STREAM_DRAW);
    } else {
        g_gl.BufferSubData(GL_DRAW_INDIRECT_BUFFER, 0, (GLsizeiptr)data_len, data);
    }
    msys_scoped_unbind_buf(GL_DRAW_INDIRECT_BUFFER, prev, restore);
}

int32_t msys_gl_multi_draw_arrays_indirect(
    uint32_t vao, uint32_t indirect_buf, uint32_t mode,
    uint64_t offset_bytes, int32_t draw_count, int32_t stride
) {
    if (!g_gl.ready || !g_gl.MultiDrawArraysIndirect ||
        !g_gl.BindVertexArray || !g_gl.BindBuffer) {
        return 0;
    }
    if (vao == 0u || indirect_buf == 0u || draw_count <= 0 || stride < 0) return 0;
    if ((offset_bytes & 3u) != 0u || (stride & 3) != 0) return 0;
    if ((uint64_t)(uintptr_t)offset_bytes != offset_bytes) return 0;

    uint64_t eff_stride = (stride == 0) ? 16u : (uint64_t)stride;
    uint64_t span = (uint64_t)(draw_count - 1) * eff_stride;
    if (offset_bytes > (uint64_t)PTRDIFF_MAX - 16u ||
        span > (uint64_t)PTRDIFF_MAX - 16u - offset_bytes) {
        return 0;
    }

    msys_cache_bind_vao((GLuint)vao);
    GLuint prev_indirect = 0u;
    int restore_indirect = 0;
    msys_scoped_bind_buf(
        GL_DRAW_INDIRECT_BUFFER, MSYS_GLC_DRAW_INDIRECT_BUF,
        GL_DRAW_INDIRECT_BUFFER_BINDING, &g_gl_cache.draw_indirect_buf,
        (GLuint)indirect_buf, &prev_indirect, &restore_indirect
    );
    msys_state_apply_baseline_if_pending();
    g_gl.MultiDrawArraysIndirect(
        (GLenum)mode,
        (const void *)(uintptr_t)offset_bytes,
        (GLsizei)draw_count,
        (GLsizei)stride
    );
    msys_scoped_unbind_buf(GL_DRAW_INDIRECT_BUFFER, prev_indirect, restore_indirect);
    return draw_count;
}

int32_t msys_gl_draw_elements_indirect(
    uint32_t vao, uint32_t ebo, uint32_t indirect_buf,
    uint32_t mode, uint32_t index_type, uint64_t offset_bytes
) {
    if (!g_gl.ready || !g_gl.DrawElementsIndirect ||
        !g_gl.BindVertexArray || !g_gl.BindBuffer) {
        return 0;
    }
    if (vao == 0u || indirect_buf == 0u || msys_index_type_size(index_type) == 0u) return 0;
    if ((offset_bytes & 3u) != 0u) return 0;
    if ((uint64_t)(uintptr_t)offset_bytes != offset_bytes) return 0;
    if (offset_bytes > (uint64_t)PTRDIFF_MAX - 20u) return 0;

    msys_cache_bind_vao((GLuint)vao);
    if (ebo != 0u) {
        msys_cache_bind_buffer(GL_ELEMENT_ARRAY_BUFFER, (GLuint)ebo);
    }
    GLuint prev_indirect = 0u;
    int restore_indirect = 0;
    msys_scoped_bind_buf(
        GL_DRAW_INDIRECT_BUFFER, MSYS_GLC_DRAW_INDIRECT_BUF,
        GL_DRAW_INDIRECT_BUFFER_BINDING, &g_gl_cache.draw_indirect_buf,
        (GLuint)indirect_buf, &prev_indirect, &restore_indirect
    );
    msys_state_apply_baseline_if_pending();
    g_gl.DrawElementsIndirect(
        (GLenum)mode,
        (GLenum)index_type,
        (const void *)(uintptr_t)offset_bytes
    );
    msys_scoped_unbind_buf(GL_DRAW_INDIRECT_BUFFER, prev_indirect, restore_indirect);
    return 1;
}

int32_t msys_gl_multi_draw_elements_indirect(
    uint32_t vao, uint32_t ebo, uint32_t indirect_buf,
    uint32_t mode, uint32_t index_type,
    uint64_t offset_bytes, int32_t draw_count, int32_t stride
) {
    if (!g_gl.ready || !g_gl.MultiDrawElementsIndirect ||
        !g_gl.BindVertexArray || !g_gl.BindBuffer) {
        return 0;
    }
    if (vao == 0u || indirect_buf == 0u || draw_count <= 0 || stride < 0) return 0;
    if (msys_index_type_size(index_type) == 0u) return 0;
    if ((offset_bytes & 3u) != 0u || (stride & 3) != 0) return 0;
    if ((uint64_t)(uintptr_t)offset_bytes != offset_bytes) return 0;

    uint64_t eff_stride = (stride == 0) ? 20u : (uint64_t)stride;
    uint64_t span = (uint64_t)(draw_count - 1) * eff_stride;
    if (offset_bytes > (uint64_t)PTRDIFF_MAX - 20u ||
        span > (uint64_t)PTRDIFF_MAX - 20u - offset_bytes) {
        return 0;
    }

    msys_cache_bind_vao((GLuint)vao);
    if (ebo != 0u) {
        msys_cache_bind_buffer(GL_ELEMENT_ARRAY_BUFFER, (GLuint)ebo);
    }
    GLuint prev_indirect = 0u;
    int restore_indirect = 0;
    msys_scoped_bind_buf(
        GL_DRAW_INDIRECT_BUFFER, MSYS_GLC_DRAW_INDIRECT_BUF,
        GL_DRAW_INDIRECT_BUFFER_BINDING, &g_gl_cache.draw_indirect_buf,
        (GLuint)indirect_buf, &prev_indirect, &restore_indirect
    );
    msys_state_apply_baseline_if_pending();
    g_gl.MultiDrawElementsIndirect(
        (GLenum)mode,
        (GLenum)index_type,
        (const void *)(uintptr_t)offset_bytes,
        (GLsizei)draw_count,
        (GLsizei)stride
    );
    msys_scoped_unbind_buf(GL_DRAW_INDIRECT_BUFFER, prev_indirect, restore_indirect);
    return draw_count;
}

static int32_t msys_multi_draw_elements_bv_impl(
    uint32_t vao, uint32_t ebo, uint32_t mode, uint32_t index_type,
    const int32_t *counts, size_t counts_len,
    const uint64_t *indices, size_t indices_len,
    const int32_t *base_verts, size_t base_verts_len,
    int32_t draw_count
) {
    if (!g_gl.ready || (!g_gl.MultiDrawElementsBaseVertex && !g_gl.DrawElementsBaseVertex) ||
        !g_gl.BindVertexArray || !g_gl.BindBuffer) {
        return 0;
    }
    if (vao == 0u || ebo == 0u || draw_count <= 0) return 0;
    if (msys_index_type_size(index_type) == 0u) return 0;
    if (!counts || !indices || !base_verts) return 0;

    size_t n = (size_t)draw_count;
    if (counts_len < n || indices_len < n || base_verts_len < n) return 0;
    if (n > (size_t)PTRDIFF_MAX / sizeof(const void *)) return 0;

    const void *stack_ptrs[MSYS_GL_MULTI_PTR_STACK];
    const void **ptrs = stack_ptrs;
    if (n <= MSYS_GL_MULTI_PTR_STACK) {
        for (size_t i = 0u; i < n; i++) {
            uint64_t off = indices[i];
            if (counts[i] < 0 || (uint64_t)(uintptr_t)off != off ||
                off > (uint64_t)PTRDIFF_MAX) {
                return 0;
            }
            stack_ptrs[i] = (const void *)(uintptr_t)off;
        }
    } else {
        for (size_t i = 0u; i < n; i++) {
            uint64_t off = indices[i];
            if (counts[i] < 0 || (uint64_t)(uintptr_t)off != off ||
                off > (uint64_t)PTRDIFF_MAX) {
                return 0;
            }
        }
        ptrs = (const void **)malloc(n * sizeof(const void *));
        if (!ptrs) return 0;
        for (size_t i = 0u; i < n; i++) {
            ptrs[i] = (const void *)(uintptr_t)indices[i];
        }
    }

    msys_cache_bind_vao((GLuint)vao);
    msys_cache_bind_buffer(GL_ELEMENT_ARRAY_BUFFER, (GLuint)ebo);
    msys_state_apply_baseline_if_pending();
    if (g_gl.MultiDrawElementsBaseVertex) {
        g_gl.MultiDrawElementsBaseVertex(
            (GLenum)mode,
            (const GLsizei *)counts,
            (GLenum)index_type,
            ptrs,
            (GLsizei)draw_count,
            (const GLint *)base_verts
        );
    } else {
        for (size_t i = 0u; i < n; i++) {
            if (counts[i] > 0) {
                g_gl.DrawElementsBaseVertex(
                    (GLenum)mode,
                    (GLsizei)counts[i],
                    (GLenum)index_type,
                    ptrs[i],
                    (GLint)base_verts[i]
                );
            }
        }
    }

    if (ptrs != stack_ptrs) {
        free(ptrs);
    }
    return draw_count;
}

int32_t msys_gl_multi_draw_elements_base_vertex(
    uint32_t vao, uint32_t ebo, uint32_t mode,
    const int32_t *counts, size_t counts_len,
    const uint64_t *indices_u32, size_t indices_u32_len,
    const int32_t *base_verts, size_t base_verts_len,
    int32_t draw_count
) {
    return msys_multi_draw_elements_bv_impl(
        vao, ebo, mode, GL_UNSIGNED_INT,
        counts, counts_len, indices_u32, indices_u32_len,
        base_verts, base_verts_len, draw_count
    );
}

int32_t msys_gl_multi_draw_elements_base_vertex_typed(
    uint32_t vao, uint32_t ebo, uint32_t mode, uint32_t index_type,
    const int32_t *counts, size_t counts_len,
    const uint64_t *indices, size_t indices_len,
    const int32_t *base_verts, size_t base_verts_len,
    int32_t draw_count
) {
    return msys_multi_draw_elements_bv_impl(
        vao, ebo, mode, index_type,
        counts, counts_len, indices, indices_len,
        base_verts, base_verts_len, draw_count
    );
}

int32_t msys_gl_multi_draw_arrays_fallback(
    uint32_t vao, uint32_t mode,
    const uint8_t *cmds_16b, size_t cmds_16b_len,
    int32_t draw_count
) {
    if (!g_gl.ready || !g_gl.BindVertexArray) return 0;
    if (vao == 0u || !cmds_16b || draw_count <= 0) return 0;
    if (!g_gl.MultiDrawArrays && !g_gl.DrawArraysInstancedBaseInstance &&
        !g_gl.DrawArraysInstanced && !g_gl.DrawArrays) {
        return 0;
    }

    size_t n = (size_t)draw_count;
    if (n > cmds_16b_len / 16u) return 0;

    int can_mda = (g_gl.MultiDrawArrays != NULL) ? 1 : 0;
    int needs_base_inst = 0;
    int needs_instanced = 0;
    size_t active = 0u;

    for (size_t i = 0u; i < n; i++) {
        uint32_t cmd[4];
        memcpy(cmd, cmds_16b + i * 16u, 16u);
        if (cmd[0] > (uint32_t)INT32_MAX ||
            cmd[1] > (uint32_t)INT32_MAX ||
            cmd[2] > (uint32_t)INT32_MAX) {
            return 0;
        }
        if (cmd[0] == 0u || cmd[1] == 0u) continue;
        active++;
        if (cmd[3] != 0u) {
            can_mda = 0;
            needs_base_inst = 1;
        }
        if (cmd[1] > 1u) {
            can_mda = 0;
            needs_instanced = 1;
        }
    }

    if (needs_base_inst && !g_gl.DrawArraysInstancedBaseInstance) {
        /* Explicit error on GL 4.1 Core (e.g. macOS) so callers switch to
         * msys_gl_multi_draw_elements_base_vertex instead of silently drawing 0. */
        return -2;
    }
    if (!can_mda && needs_instanced &&
        !g_gl.DrawArraysInstancedBaseInstance && !g_gl.DrawArraysInstanced) {
        return 0;
    }
    if (active == 0u) return draw_count;

    msys_cache_bind_vao((GLuint)vao);
    msys_state_apply_baseline_if_pending();
    if (can_mda) {
        GLint stack_first[MSYS_GL_MULTI_STACK];
        GLsizei stack_count[MSYS_GL_MULTI_STACK];
        size_t batch = 0u;
        for (size_t i = 0u; i < n; i++) {
            uint32_t cmd[4];
            memcpy(cmd, cmds_16b + i * 16u, 16u);
            if (cmd[0] == 0u || cmd[1] == 0u) continue;
            stack_first[batch] = (GLint)cmd[2];
            stack_count[batch] = (GLsizei)cmd[0];
            batch++;
            if (batch == MSYS_GL_MULTI_STACK) {
                g_gl.MultiDrawArrays((GLenum)mode, stack_first, stack_count, (GLsizei)batch);
                batch = 0u;
            }
        }
        if (batch > 0u) {
            g_gl.MultiDrawArrays((GLenum)mode, stack_first, stack_count, (GLsizei)batch);
        }
    } else if (needs_base_inst) {
        for (size_t i = 0u; i < n; i++) {
            uint32_t cmd[4];
            memcpy(cmd, cmds_16b + i * 16u, 16u);
            if (cmd[0] == 0u || cmd[1] == 0u) continue;
            g_gl.DrawArraysInstancedBaseInstance(
                (GLenum)mode, (GLint)cmd[2], (GLsizei)cmd[0], (GLsizei)cmd[1], (GLuint)cmd[3]
            );
        }
    } else {
        for (size_t i = 0u; i < n; i++) {
            uint32_t cmd[4];
            memcpy(cmd, cmds_16b + i * 16u, 16u);
            if (cmd[0] == 0u || cmd[1] == 0u) continue;
            if (cmd[1] == 1u && g_gl.DrawArrays) {
                g_gl.DrawArrays((GLenum)mode, (GLint)cmd[2], (GLsizei)cmd[0]);
            } else if (g_gl.DrawArraysInstanced) {
                g_gl.DrawArraysInstanced(
                    (GLenum)mode, (GLint)cmd[2], (GLsizei)cmd[0], (GLsizei)cmd[1]
                );
            } else {
                g_gl.DrawArraysInstancedBaseInstance(
                    (GLenum)mode, (GLint)cmd[2], (GLsizei)cmd[0], (GLsizei)cmd[1], 0u
                );
            }
        }
    }
    return draw_count;
}

uint64_t msys_gl_fence_create(void) {
    if (!g_gl.ready || !msys_gl_has_full_sync()) return 0u;
    GLsync sync = g_gl.FenceSync(GL_SYNC_GPU_COMMANDS_COMPLETE, 0u);
    if (!sync) return 0u;
    uintptr_t addr = 0u;
    memcpy(&addr, &sync, sizeof(addr));
    return (uint64_t)addr;
}

int32_t msys_gl_fence_wait(uint64_t fence, uint64_t timeout_ns) {
    if (!g_gl.ready || fence == 0u) return 0;
    if (!g_gl.ClientWaitSync || (uint64_t)(uintptr_t)fence != fence) return -1;
    uintptr_t addr = (uintptr_t)fence;
    GLsync sync = NULL;
    memcpy(&sync, &addr, sizeof(sync));
    GLbitfield flags = (timeout_ns > 0u) ? GL_SYNC_FLUSH_COMMANDS_BIT : 0u;
    GLenum res = g_gl.ClientWaitSync(sync, flags, (GLuint64)timeout_ns);
    if (res == GL_ALREADY_SIGNALED || res == GL_CONDITION_SATISFIED) return 1;
    if (res == GL_TIMEOUT_EXPIRED) return 0;
    return -1;
}

void msys_gl_fence_delete(uint64_t fence) {
    if (!g_gl.ready || fence == 0u || !g_gl.DeleteSync) return;
    if ((uint64_t)(uintptr_t)fence != fence) return;
    uintptr_t addr = (uintptr_t)fence;
    GLsync sync = NULL;
    memcpy(&sync, &addr, sizeof(sync));
    g_gl.DeleteSync(sync);
}

uint32_t msys_gl_create_storage_buffer(uint64_t size_bytes, uint32_t flags) {
    if (!g_gl.ready || !g_gl.BufferStorage || !g_gl.GenBuffers || !g_gl.BindBuffer) return 0u;
    if (size_bytes == 0u || size_bytes > (uint64_t)PTRDIFF_MAX) return 0u;
    GLuint buf = 0u;
    g_gl.GenBuffers(1, &buf);
    if (buf == 0u) return 0u;
    GLuint prev = msys_cache_peek_u32(
        MSYS_GLC_ARRAY_BUF, GL_ARRAY_BUFFER_BINDING, &g_gl_cache.array_buf
    );
    msys_drain_errors();
    if (buf != prev) g_gl.BindBuffer(GL_ARRAY_BUFFER, buf);
    g_gl.BufferStorage(GL_ARRAY_BUFFER, (GLsizeiptr)size_bytes, NULL, (GLbitfield)flags);
    GLenum err = g_gl.GetError ? g_gl.GetError() : GL_NO_ERROR;
    if (buf != prev) g_gl.BindBuffer(GL_ARRAY_BUFFER, prev);
    if (err != GL_NO_ERROR) {
        msys_gl_delete_buffer((uint32_t)buf);
        return 0u;
    }
    msys_stream_buf_untrack(buf);
    return buf;
}

uint64_t msys_gl_map_buffer_range(
    uint32_t target, uint32_t buf, int64_t offset, int64_t length, uint32_t access_bits
) {
    if (!g_gl.ready || !g_gl.BindBuffer || !g_gl.MapBufferRange) return 0u;
    if (buf == 0u || offset < 0 || length <= 0 || access_bits == 0u) return 0u;
    if ((uint64_t)offset > (uint64_t)PTRDIFF_MAX ||
        (uint64_t)length > (uint64_t)PTRDIFF_MAX ||
        (uint64_t)offset > (uint64_t)PTRDIFF_MAX - (uint64_t)length) {
        return 0u;
    }
    GLenum t = target != 0u ? (GLenum)target : GL_ARRAY_BUFFER;
    GLenum pname = msys_buffer_binding_pname(t);
    if (pname == 0u) return 0u;

    GLuint prev = 0u;
    int changed = 0;
    if (!msys_temp_bind_buf(t, pname, (GLuint)buf, &prev, &changed)) return 0u;
    void *ptr = g_gl.MapBufferRange(t, (GLintptr)offset, (GLsizeiptr)length, (GLbitfield)access_bits);
    if (changed) g_gl.BindBuffer(t, prev);
    if (!ptr) return 0u;
    uintptr_t addr = 0u;
    memcpy(&addr, &ptr, sizeof(addr));
    return (uint64_t)addr;
}

int32_t msys_gl_unmap_buffer(uint32_t target, uint32_t buf) {
    if (!g_gl.ready || !g_gl.BindBuffer || !g_gl.UnmapBuffer || buf == 0u) return -1;
    GLenum t = target != 0u ? (GLenum)target : GL_ARRAY_BUFFER;
    GLenum pname = msys_buffer_binding_pname(t);
    if (pname == 0u) return -1;

    GLuint prev = 0u;
    int changed = 0;
    if (!msys_temp_bind_buf(t, pname, (GLuint)buf, &prev, &changed)) return -1;
    GLboolean ok = g_gl.UnmapBuffer(t);
    if (changed) g_gl.BindBuffer(t, prev);
    return ok != GL_FALSE ? 1 : 0;
}

void msys_gl_flush_mapped_buffer_range(
    uint32_t target, uint32_t buf, int64_t offset, int64_t length
) {
    if (!g_gl.ready || !g_gl.BindBuffer || !g_gl.FlushMappedBufferRange) return;
    if (buf == 0u || offset < 0 || length <= 0) return;
    if ((uint64_t)offset > (uint64_t)PTRDIFF_MAX ||
        (uint64_t)length > (uint64_t)PTRDIFF_MAX ||
        (uint64_t)offset > (uint64_t)PTRDIFF_MAX - (uint64_t)length) {
        return;
    }
    GLenum t = target != 0u ? (GLenum)target : GL_ARRAY_BUFFER;
    GLenum pname = msys_buffer_binding_pname(t);
    if (pname == 0u) return;

    GLuint prev = 0u;
    int changed = 0;
    if (!msys_temp_bind_buf(t, pname, (GLuint)buf, &prev, &changed)) return;
    g_gl.FlushMappedBufferRange(t, (GLintptr)offset, (GLsizeiptr)length);
    if (changed) g_gl.BindBuffer(t, prev);
}

int32_t msys_gl_copy_buffer_sub_data(
    uint32_t src_buf, uint32_t dst_buf,
    uint64_t src_off, uint64_t dst_off, uint64_t size
) {
    if (!g_gl.ready || !g_gl.CopyBufferSubData || !g_gl.BindBuffer) {
        return 0;
    }
    if (src_buf == 0u || dst_buf == 0u || size == 0u) return 0;
    if (src_off > (uint64_t)PTRDIFF_MAX || dst_off > (uint64_t)PTRDIFF_MAX ||
        size > (uint64_t)PTRDIFF_MAX ||
        src_off > (uint64_t)PTRDIFF_MAX - size ||
        dst_off > (uint64_t)PTRDIFF_MAX - size) {
        return 0;
    }
    if (src_buf == dst_buf) {
        if (src_off < dst_off + size && dst_off < src_off + size) {
            return 0;
        }
    }

    GLuint prev_read = 0u;
    int restore_read = 0;
    msys_scoped_bind_buf(
        GL_COPY_READ_BUFFER, MSYS_GLC_COPY_READ_BUF,
        GL_COPY_READ_BUFFER, &g_gl_cache.copy_read_buf,
        (GLuint)src_buf, &prev_read, &restore_read
    );
    GLuint prev_write = 0u;
    int restore_write = 0;
    msys_scoped_bind_buf(
        GL_COPY_WRITE_BUFFER, MSYS_GLC_COPY_WRITE_BUF,
        GL_COPY_WRITE_BUFFER, &g_gl_cache.copy_write_buf,
        (GLuint)dst_buf, &prev_write, &restore_write
    );
    g_gl.CopyBufferSubData(
        GL_COPY_READ_BUFFER, GL_COPY_WRITE_BUFFER,
        (GLintptr)src_off, (GLintptr)dst_off, (GLsizeiptr)size
    );
    msys_scoped_unbind_buf(GL_COPY_WRITE_BUFFER, prev_write, restore_write);
    msys_scoped_unbind_buf(GL_COPY_READ_BUFFER, prev_read, restore_read);
    return 1;
}

int32_t msys_gl_draw_elements_base_vertex(
    uint32_t vao, uint32_t ebo, uint32_t mode,
    int32_t count, uint32_t index_type,
    uint64_t index_offset_bytes, int32_t base_vertex
) {
    if (!g_gl.ready || !g_gl.DrawElementsBaseVertex ||
        !g_gl.BindVertexArray || !g_gl.BindBuffer) {
        return 0;
    }
    if (vao == 0u || count <= 0) return 0;
    uint64_t elem_size = msys_index_type_size(index_type);
    if (elem_size == 0u || (index_offset_bytes & (elem_size - 1u)) != 0u) return 0;
    if ((uint64_t)(uintptr_t)index_offset_bytes != index_offset_bytes ||
        index_offset_bytes > (uint64_t)PTRDIFF_MAX) {
        return 0;
    }
    msys_cache_bind_vao((GLuint)vao);
    if (ebo != 0u) {
        msys_cache_bind_buffer(GL_ELEMENT_ARRAY_BUFFER, (GLuint)ebo);
    }
    msys_state_apply_baseline_if_pending();
    g_gl.DrawElementsBaseVertex(
        (GLenum)mode,
        (GLsizei)count,
        (GLenum)index_type,
        (const void *)(uintptr_t)index_offset_bytes,
        (GLint)base_vertex
    );
    return 1;
}
