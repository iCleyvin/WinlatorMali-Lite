R='src/'
def sub(p,a,b,n=1):
    s=open(R+p).read(); assert a in s,(p,a[:70]); open(R+p,'w').write(s.replace(a,b,n))
C='dxvk/dxvk_context.cpp'; H='dxvk/dxvk_context.h'
for p in (C,'d3d9/d3d9_device.cpp','d3d9/d3d9_query.cpp'):
    s=open(R+p).read(); open(R+p,'w').write('#include <map>\n#include "../util/util_pova.h"\n'+s)
sub(H,'void spillRenderPass(bool suspend);','void spillRenderPass(bool suspend, int line = __builtin_LINE());\n\n    bool     m_povaPartial = false;\n    bool     m_povaGrow    = false;\n    VkRect2D m_povaArea    = { };\n    void povaChooseArea();\n    bool povaScissorFits() const;')
s=open(R+H).read(); i=s.index('  public:',s.index('class DxvkContext : public RcObject')); s=s[:i]+'  public:\n\n    static void povaCount(int line);\n'+s[i+len('  public:'):]; open(R+H,'w').write(s)
sub(C,'void DxvkContext::spillRenderPass(bool suspend) {\n    if (m_flags.test(DxvkContextFlag::GpRenderPassBound)) {',
'''void DxvkContext::povaCount(int line) {
    // line 0: fin de cuadro. Solo lo llama el hilo CS.
    static std::map<int, uint32_t> counts;
    static uint32_t frames = 0;
    static int64_t  start  = 0;
    if (line) { if (pova::stats) counts[line]++; return; }
    if (!start) { pova::reload(); start = pova::nowUs(); }
    if (++frames < 100) return;
    int64_t now = pova::nowUs();
    if (pova::stats) if (FILE* f = std::fopen("dxvk-pova.log", "a")) {
      std::fprintf(f, "fps=%.1f flush=%d area=%d event=%d occ=%d | espera evento=%.1fms oclusion=%.1fms fingidas=%.1f/%.1f |",
        frames * 1e6 / double(now - start), int(pova::flushUs), int(pova::area), int(pova::event), int(pova::occ),
        pova::waitEventUs.exchange(0) / 1e3 / frames, pova::waitOccUs.exchange(0) / 1e3 / frames,
        double(pova::fakeEvent.exchange(0)) / frames, double(pova::fakeOcc.exchange(0)) / frames);
      for (const auto& c : counts)
        std::fprintf(f, " L%d=%.1f", c.first, double(c.second) / frames);
      std::fprintf(f, "\\n");
      std::fclose(f);
    }
    counts.clear(); frames = 0; start = now;
    pova::reload();
  }


  bool DxvkContext::povaScissorFits() const {
    const VkRect2D& s = m_state.vp.scissorRects[0];
    const VkRect2D& a = m_povaArea;
    return m_state.gp.state.rs.viewportCount() == 1
        && s.offset.x >= a.offset.x && s.offset.y >= a.offset.y
        && s.offset.x + int32_t(s.extent.width)  <= a.offset.x + int32_t(a.extent.width)
        && s.offset.y + int32_t(s.extent.height) <= a.offset.y + int32_t(a.extent.height);
  }


  void DxvkContext::povaChooseArea() {
    constexpr int32_t Align = 32;
    m_povaPartial = false;
    bool grow = m_povaGrow;
    m_povaGrow = false;

    if (!pova::area || grow || m_state.gp.state.rs.viewportCount() != 1)
      return;

    // Solo si todo se carga tal cual: una limpieza o un descarte afectan a la imagen entera
    const auto& fb  = m_state.om.framebufferInfo;
    const auto& ops = m_state.om.renderPassOps;

    for (uint32_t i = 0; i < MaxNumRenderTargets; i++) {
      if (fb.getColorTarget(i).view != nullptr
       && (ops.colorOps[i].loadOp != VK_ATTACHMENT_LOAD_OP_LOAD
        || ops.colorOps[i].loadLayout == VK_IMAGE_LAYOUT_UNDEFINED))
        return;
    }

    if (fb.getDepthTarget().view != nullptr
     && (ops.depthOps.loadOpD != VK_ATTACHMENT_LOAD_OP_LOAD
      || ops.depthOps.loadOpS != VK_ATTACHMENT_LOAD_OP_LOAD
      || ops.depthOps.loadLayout == VK_IMAGE_LAYOUT_UNDEFINED))
      return;

    const VkRect2D& s = m_state.vp.scissorRects[0];
    int32_t w = fb.size().width, h = fb.size().height;
    int32_t x0 = std::max(0, s.offset.x) & ~(Align - 1);
    int32_t y0 = std::max(0, s.offset.y) & ~(Align - 1);
    int32_t x1 = std::min(w, (s.offset.x + int32_t(s.extent.width)  + Align - 1) & ~(Align - 1));
    int32_t y1 = std::min(h, (s.offset.y + int32_t(s.extent.height) + Align - 1) & ~(Align - 1));

    if (x1 <= x0 || y1 <= y0 || s.offset.x < 0 || s.offset.y < 0)
      return;

    // No compensa si cubre casi todo
    if (int64_t(x1 - x0) * (y1 - y0) * 10 >= int64_t(w) * h * 9)
      return;

    m_povaPartial = true;
    m_povaArea = VkRect2D { { x0, y0 }, { uint32_t(x1 - x0), uint32_t(y1 - y0) } };
    povaCount(200000 + int(int64_t(x1 - x0) * (y1 - y0) * 10 / (int64_t(w) * h)));
  }


  void DxvkContext::spillRenderPass(bool suspend, int line) {
    if (m_flags.test(DxvkContextFlag::GpRenderPassBound)) {
      povaCount(line);
      m_povaPartial = false;''')
sub(C,'''      this->renderPassBindFramebuffer(
        m_state.om.framebufferInfo,''','''      this->povaChooseArea();
      this->renderPassBindFramebuffer(
        m_state.om.framebufferInfo,''')
sub(C,'''    renderArea.extent = VkExtent2D { fbSize.width, fbSize.height };
''','''    renderArea.extent = VkExtent2D { fbSize.width, fbSize.height };

    if (m_povaPartial)
      renderArea = m_povaArea;
''')
sub(C,'''    if (!m_flags.test(DxvkContextFlag::GpRenderPassBound))
      this->startRenderPass();
    
    if (m_flags.test(DxvkContextFlag::GpDirtyIndexBuffer) && Indexed) {''','''    if (m_povaPartial && m_flags.test(DxvkContextFlag::GpDirtyViewport) && !this->povaScissorFits()) {
      // El dibujo se sale del trozo cargado: se sigue con la imagen entera
      m_povaGrow = true;
      this->spillRenderPass(true);
    }

    if (!m_flags.test(DxvkContextFlag::GpRenderPassBound))
      this->startRenderPass();
    
    if (m_flags.test(DxvkContextFlag::GpDirtyIndexBuffer) && Indexed) {''')
# las limpiezas dentro del pase cubren más que el recorte
s=open(R+C).read()
for fn in ('void DxvkContext::clearRenderTarget(','void DxvkContext::clearImageViewFb('):
    i=s.index(') {\n',s.index(fn))+4; s=s[:i]+'    if (m_povaPartial)\n      this->spillRenderPass(true);\n\n'+s[i:]
open(R+C,'w').write(s)
sub('d3d9/d3d9_device.cpp','''    uint32_t pending = m_dxvkDevice->pendingSubmissions();

    if (StrongHint''','''    uint32_t pending = m_dxvkDevice->pendingSubmissions();

    if (int us = pova::flushUs) {
      if (StrongHint && dxvk::high_resolution_clock::now() - m_lastFlush >= std::chrono::microseconds(us))
        Flush();
      return;
    }

    if (StrongHint''')
Q='d3d9/d3d9_query.cpp'
sub(Q,'''    HRESULT hr = this->GetQueryData(pData, dwSize);
''','''    HRESULT hr = this->GetQueryData(pData, dwSize);

    if (hr == S_FALSE && m_state == D3D9_VK_QUERY_ENDED) {
      if (pova::event && m_queryType == D3DQUERYTYPE_EVENT) {
        pova::fakeEvent++;
        if (pData && dwSize) *static_cast<BOOL*>(pData) = TRUE;
        return D3D_OK;
      }

      if (pova::occ && m_queryType == D3DQUERYTYPE_OCCLUSION) {
        pova::fakeOcc++;
        if (pData && dwSize >= sizeof(DWORD)) *static_cast<DWORD*>(pData) = 0xffff;
        return D3D_OK;
      }

      if (!m_povaWait) m_povaWait = pova::nowUs();
    } else if (m_povaWait) {
      (m_queryType == D3DQUERYTYPE_EVENT ? pova::waitEventUs : pova::waitOccUs) += pova::nowUs() - m_povaWait;
      m_povaWait = 0;
    }
''')
sub('d3d9/d3d9_query.h','    std::atomic<uint32_t> m_resetCtr','    int64_t m_povaWait = 0;\n\n    std::atomic<uint32_t> m_resetCtr')
p=R+'d3d9/d3d9_swapchain.cpp'; s=open(p).read(); i=s.index('m_parent->EmitCs([this,',s.index('SubmitPresent(const vk::PresenterSync')); j=s.index('{',s.index(']',i)); s=s[:j+1]+'\n      DxvkContext::povaCount(0);'+s[j+1:]; open(p,'w').write(s)
# --- solape de geometría y pintado entre pases ---
sub(H,'    bool povaScissorFits() const;','''    bool povaScissorFits() const;

    struct PovaTrace {
      bool     on = false;
      uint32_t draws = 0, mask = 0, blend = 0, zwrite = 0, stencil = 0;
      VkRect2D sc = { };
    } m_povaTrace;
    static bool povaTracing();
    void povaTraceBegin();
    void povaTraceDraw();
    void povaTraceEnd(int line);''')
sub(C,'''    renderPassOps.barrier.dstStages = VK_PIPELINE_STAGE_ALL_COMMANDS_BIT;''','''    renderPassOps.barrier.dstStages = pova::solapa
      ? PovaFragStages : VkPipelineStageFlags(VK_PIPELINE_STAGE_ALL_COMMANDS_BIT);''')
s=open(R+C).read()
i=s.index('namespace dxvk {')+len('namespace dxvk {')
s=s[:i]+'''

  // Etapas de pintado. Un pase que solo espera en ellas deja que la GPU prepare
  // su geometría mientras termina de pintarse el anterior.
  constexpr VkPipelineStageFlags PovaFragStages
    = VK_PIPELINE_STAGE_FRAGMENT_SHADER_BIT
    | VK_PIPELINE_STAGE_EARLY_FRAGMENT_TESTS_BIT
    | VK_PIPELINE_STAGE_LATE_FRAGMENT_TESTS_BIT
    | VK_PIPELINE_STAGE_COLOR_ATTACHMENT_OUTPUT_BIT;
  constexpr VkAccessFlags PovaFragAccess
    = VK_ACCESS_SHADER_READ_BIT
    | VK_ACCESS_INPUT_ATTACHMENT_READ_BIT
    | VK_ACCESS_COLOR_ATTACHMENT_READ_BIT
    | VK_ACCESS_COLOR_ATTACHMENT_WRITE_BIT
    | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_READ_BIT
    | VK_ACCESS_DEPTH_STENCIL_ATTACHMENT_WRITE_BIT;
  constexpr int PovaLight = 900001;  // tras este corte empieza otro pase enseguida
'''+s[i:]
# transiciones al cambiar de destino
for fn in ('void DxvkContext::transitionColorAttachment(','void DxvkContext::transitionDepthAttachment('):
    k=s.index(fn); e=s.index('\n  }\n',k); b=s[k:e]
    b=b.replace('''        attachment.view->imageInfo().stages,
        attachment.view->imageInfo().access);''','''        light ? attachment.view->imageInfo().stages & PovaFragStages : attachment.view->imageInfo().stages,
        light ? attachment.view->imageInfo().access & PovaFragAccess : attachment.view->imageInfo().access);''')
    b=b.replace('          VkImageLayout           oldLayout) {','          VkImageLayout           oldLayout,\n          bool                    light) {')
    s=s[:k]+b+s[e:]
k=s.index('void DxvkContext::updateRenderTargetLayouts('); e=s.index('\n  }\n',k); b=s[k:e]
assert b.count('m_rtLayouts.color[i]);')==1 and b.count('m_rtLayouts.depth);')==1
b=b.replace('m_rtLayouts.color[i]);','m_rtLayouts.color[i], pova::solapa);').replace('m_rtLayouts.depth);','m_rtLayouts.depth, pova::solapa);')
s=s[:k]+b+s[e:]
# cortes que no son un simple cambio de destino: barrera completa, como antes
k=s.index('      this->renderPassUnbindFramebuffer();\n\n      if (suspend)')
s=s[:k]+'''      this->renderPassUnbindFramebuffer();
      this->povaTraceEnd(line);

      if (pova::solapa && line != PovaLight) {
        VkMemoryBarrier full = { VK_STRUCTURE_TYPE_MEMORY_BARRIER, nullptr,
          VK_ACCESS_MEMORY_WRITE_BIT, VK_ACCESS_MEMORY_READ_BIT | VK_ACCESS_MEMORY_WRITE_BIT };
        m_cmd->cmdPipelineBarrier(DxvkCmdBuffer::ExecBuffer,
          VK_PIPELINE_STAGE_ALL_GRAPHICS_BIT, VK_PIPELINE_STAGE_ALL_COMMANDS_BIT,
          0, 1, &full, 0, nullptr, 0, nullptr);
      }

      if (suspend)'''+s[k+len('      this->renderPassUnbindFramebuffer();\n\n      if (suspend)'):]
a='''      m_flags.clr(DxvkContextFlag::GpDirtyFramebuffer);

      this->spillRenderPass(true);'''
assert a in s; s=s.replace(a,a.replace('(true)','(true, PovaLight)'))
a='''      m_povaGrow = true;
      this->spillRenderPass(true);'''
assert a in s; s=s.replace(a,a.replace('(true)','(true, PovaLight)'))
# traza
a='''      // Track the final layout of each render target
      this->applyRenderTargetStoreLayouts();'''
assert a in s; s=s.replace(a,'      this->povaTraceBegin();\n\n'+a)
k=s.index('bool DxvkContext::commitGraphicsState()'); e=s.index('    return true;\n  }\n',k)
s=s[:e]+'    if (m_povaTrace.on)\n      this->povaTraceDraw();\n\n'+s[e:]
a='  bool DxvkContext::povaScissorFits() const {'
s=s.replace(a,'''  static int   g_povaTraceLeft = 0;
  static FILE* g_povaTraceFile = nullptr;


  bool DxvkContext::povaTracing() {
    return g_povaTraceFile != nullptr;
  }


  void DxvkContext::povaTraceBegin() {
    m_povaTrace = PovaTrace();
    if (!(m_povaTrace.on = povaTracing())) return;
    const auto& fb  = m_state.om.framebufferInfo;
    const auto& ops = m_state.om.renderPassOps;
    auto c = fb.getColorTarget(0).view; auto d = fb.getDepthTarget().view;
    std::fprintf(g_povaTraceFile, "%ux%u c=%05x f%d l%d d=%05x f%d l%d/%d ",
      fb.size().width, fb.size().height,
      c != nullptr ? unsigned(uintptr_t(c->image().ptr()) >> 4) & 0xfffff : 0, c != nullptr ? int(c->info().format) : 0, int(ops.colorOps[0].loadOp),
      d != nullptr ? unsigned(uintptr_t(d->image().ptr()) >> 4) & 0xfffff : 0, d != nullptr ? int(d->info().format) : 0, int(ops.depthOps.loadOpD), int(ops.depthOps.loadOpS));
  }


  void DxvkContext::povaTraceDraw() {
    auto& t = m_povaTrace;
    const auto& st = m_state.gp.state;
    t.draws++;
    t.mask    |= uint32_t(st.omBlend[0].colorWriteMask());
    t.blend   += st.omBlend[0].blendEnable() ? 1 : 0;
    t.zwrite  += st.ds.enableDepthWrite() ? 1 : 0;
    t.stencil += st.ds.enableStencilTest() ? 1 : 0;
    const VkRect2D& s = m_state.vp.scissorRects[0];
    if (t.draws == 1) { t.sc = s; return; }
    int32_t x1 = std::max(t.sc.offset.x + int32_t(t.sc.extent.width),  s.offset.x + int32_t(s.extent.width));
    int32_t y1 = std::max(t.sc.offset.y + int32_t(t.sc.extent.height), s.offset.y + int32_t(s.extent.height));
    t.sc.offset.x = std::min(t.sc.offset.x, s.offset.x); t.sc.offset.y = std::min(t.sc.offset.y, s.offset.y);
    t.sc.extent = { uint32_t(x1 - t.sc.offset.x), uint32_t(y1 - t.sc.offset.y) };
  }


  void DxvkContext::povaTraceEnd(int line) {
    if (!m_povaTrace.on || !povaTracing()) return;
    const auto& t = m_povaTrace;
    std::fprintf(g_povaTraceFile, "dib=%u mez=%u z=%u st=%u masc=%x rec=%d,%d+%ux%u fin=L%d\\n",
      t.draws, t.blend, t.zwrite, t.stencil, t.mask, t.sc.offset.x, t.sc.offset.y, t.sc.extent.width, t.sc.extent.height, line);
    m_povaTrace.on = false;
  }


'''+a)
a='    static int64_t  start  = 0;\n'
assert a in s; s=s.replace(a,a+'''    static int      traced = 0;
    if (!line) {
      if (g_povaTraceFile && --g_povaTraceLeft <= 0) { std::fclose(g_povaTraceFile); g_povaTraceFile = nullptr; }
      else if (g_povaTraceFile) std::fprintf(g_povaTraceFile, "=== cuadro\\n");
      if (int(pova::traza) != traced) {
        traced = pova::traza;
        if (traced && !g_povaTraceFile) { g_povaTraceFile = std::fopen("dxvk-traza.log", "w"); g_povaTraceLeft = 3; }
      }
    }
''')
s=s.replace('"fps=%.1f flush=%d area=%d','"fps=%.1f solapa=%d flush=%d area=%d').replace('double(now - start), int(pova::flushUs)','double(now - start), int(pova::solapa), int(pova::flushUs)')
# las variables globales deben ir antes de povaCount
g='  static int   g_povaTraceLeft = 0;\n  static FILE* g_povaTraceFile = nullptr;\n\n\n'
s=s.replace(g,''); k=s.index('  void DxvkContext::povaCount(int line) {'); s=s[:k]+g+s[k:]
open(R+C,'w').write(s)
h=open(R+H).read()
import re
for fn in ('transitionColorAttachment','transitionDepthAttachment'):
    k=h.index('void '+fn+'('); e=h.index(');',k); h=h[:e]+',\n            bool                    light = false'+h[e:]
open(R+H,'w').write(h)
# --- juntar pases: conservar el color con la escritura apagada ---
V='d3d9/d3d9_device.cpp'; VH='d3d9/d3d9_device.h'; T='d3d9/d3d9_common_texture.h'
sub(T,'  private:','    // Último cuadro en que se dibujó en esta imagen como color\n    uint32_t povaFrame = ~0u;\n\n  private:')
sub(VH,'    void BindFramebuffer();','    void BindFramebuffer();\n\n    bool PovaSamplesTarget(uint32_t Index) const;\n    uint32_t m_povaKept  = 0;\n    uint32_t m_povaFrame = 0;')
sub(V,'''      if (!m_state.renderStates[ColorWriteIndex(i)])
        continue;

      attachments.color[i] = {''','''      D3D9CommonTexture* rtTexture = m_state.renderTargets[i]->GetCommonTexture();

      if (!m_state.renderStates[ColorWriteIndex(i)]) {
        // Si se estaba usando y va a seguir, soltarla parte el pase en dos
        if (!pova::funde || m_state.depthStencil == nullptr
         || m_povaFrame - rtTexture->povaFrame > 1
         || m_state.renderTargets[i]->GetSurfaceExtent().width  != m_state.depthStencil->GetSurfaceExtent().width
         || m_state.renderTargets[i]->GetSurfaceExtent().height != m_state.depthStencil->GetSurfaceExtent().height
         || PovaSamplesTarget(i))
          continue;

        m_povaKept |= 1 << i;
      } else
        rtTexture->povaFrame = m_povaFrame;

      attachments.color[i] = {''')
sub(V,'''    DxvkRenderTargets attachments;

    bool srgb''','''    DxvkRenderTargets attachments;
    m_povaKept = 0;

    bool srgb''')
sub(V,'  void D3D9DeviceEx::BindFramebuffer() {','''  bool D3D9DeviceEx::PovaSamplesTarget(uint32_t Index) const {
    IDirect3DBaseTexture9* base = m_state.renderTargets[Index]->GetBaseTexture();

    if (base == nullptr)
      return false;

    for (uint32_t i : bit::BitMask(m_activeRTTextures)) {
      if (m_state.textures[i] == base)
        return true;
    }

    return false;
  }


  void D3D9DeviceEx::BindFramebuffer() {''')
sub(V,'''  void D3D9DeviceEx::PrepareDraw(D3DPRIMITIVETYPE PrimitiveType) {
''','''  void D3D9DeviceEx::PrepareDraw(D3DPRIMITIVETYPE PrimitiveType) {
    // Una imagen conservada no puede leerse a la vez como textura
    for (uint32_t i : bit::BitMask(m_povaKept)) {
      if (unlikely(PovaSamplesTarget(i)))
        m_flags.set(D3D9DeviceFlag::DirtyFramebuffer);
    }

''')
p=R+'d3d9/d3d9_swapchain.cpp'; s=open(p).read(); k=s.index('void D3D9SwapChainEx::SubmitPresent('); k=s.index('{',k)+1; s=s[:k]+'\n    m_parent->PovaNextFrame();\n'+s[k:]; open(p,'w').write(s)
s=open(R+VH).read(); k=s.index('    void FlushImplicit(BOOL StrongHint);'); s=s[:k]+'    void PovaNextFrame() { m_povaFrame++; }\n\n'+s[k:]; open(R+VH,'w').write(s)
# --- no recargar lo que se va a repintar entero ---
sub(H,'    bool povaScissorFits() const;','    bool povaScissorFits() const;\n    uint32_t m_povaVerts = 0;\n    void povaSkipLoad();')
s=open(R+C).read()
for fn,arg in (('void DxvkContext::draw(','vertexCount'),('void DxvkContext::drawIndexed(','indexCount')):
    k=s.index(fn); k=s.index(') {\n',k)+4; s=s[:k]+'    m_povaVerts = '+arg+';\n'+s[k:]
s=s.replace('      this->povaChooseArea();\n','      this->povaSkipLoad();\n      this->povaChooseArea();\n')
a='  bool DxvkContext::povaScissorFits() const {'
s=s.replace(a,'''  void DxvkContext::povaSkipLoad() {
    if (!pova::nocarga || m_povaVerts < 3 || m_povaVerts > 6)
      return;

    auto& fb  = m_state.om.framebufferInfo;
    auto& ops = m_state.om.renderPassOps;
    const auto& st    = m_state.gp.state;
    const auto& color = fb.getColorTarget(0);

    if (color.view == nullptr || fb.numAttachments() != 1 || fb.size().layers != 1
     || ops.colorOps[0].loadOp != VK_ATTACHMENT_LOAD_OP_LOAD
     || st.omBlend[0].blendEnable() || st.omBlend[0].colorWriteMask() != 0xf
     || st.rs.viewportCount() != 1)
      return;

    const VkViewport& v = m_state.vp.viewports[0];
    const VkRect2D&   r = m_state.vp.scissorRects[0];
    float w = float(fb.size().width), h = float(fb.size().height);
    float y0 = std::min(v.y, v.y + v.height), y1 = std::max(v.y, v.y + v.height);

    if (r.offset.x > 0 || r.offset.y > 0 || r.extent.width < fb.size().width || r.extent.height < fb.size().height
     || v.x > 1.0f || y0 > 1.0f || v.x + v.width < w || y1 < h)
      return;

    ops.colorOps[0].loadOp     = VK_ATTACHMENT_LOAD_OP_DONT_CARE;
    ops.colorOps[0].loadLayout = VK_IMAGE_LAYOUT_UNDEFINED;
    povaCount(300000);
  }


'''+a)
s=s.replace('"fps=%.1f solapa=%d','"fps=%.1f funde=%d nocarga=%d solapa=%d').replace('int(pova::solapa), int(pova::flushUs)','int(pova::funde), int(pova::nocarga), int(pova::solapa), int(pova::flushUs)')
open(R+C,'w').write(s)
# --- protección: imagen dibujada que se lee desde el sombreador de vértices ---
for p in (C,):
    s=open(R+p).read(); s=s.replace('if (pova::solapa && line != PovaLight)','if (PovaOverlap() && line != PovaLight)').replace('m_rtLayouts.color[i], pova::solapa);','m_rtLayouts.color[i], PovaOverlap());').replace('m_rtLayouts.depth, pova::solapa);','m_rtLayouts.depth, PovaOverlap());').replace('dstStages = pova::solapa\n','dstStages = PovaOverlap()\n')
    s=s.replace('  constexpr int PovaLight = 900001;','  inline bool PovaOverlap() { return pova::solapa && !pova::vtf; }\n  constexpr int PovaLight = 900001;'); open(R+p,'w').write(s)
sub(V,'''    m_dirtyTextures |= 1u << StateSampler;

    UpdateActiveTextures(StateSampler, combinedUsage);''','''    m_dirtyTextures |= 1u << StateSampler;

    if (unlikely(StateSampler >= caps::MaxTexturesPS && (newUsage & (D3DUSAGE_RENDERTARGET | D3DUSAGE_DEPTHSTENCIL))))
      pova::vtf = true;

    UpdateActiveTextures(StateSampler, combinedUsage);''')

# --- esperar dormido a una consulta en la que el juego insiste ---
sub(Q,'''      if (!m_povaWait) m_povaWait = pova::nowUs();''','''      if (!m_povaWait) { m_povaWait = pova::nowUs(); m_povaPolls = 0; }

      // Un juego que pregunta una vez por cuadro no llega aquí; uno que da vueltas, sí
      if (pova::duerme && ++m_povaPolls > 8 && (dwGetDataFlags & D3DGETDATA_FLUSH))
        pova::rest(pova::duerme);''')
sub('d3d9/d3d9_query.h','    int64_t m_povaWait = 0;','    int64_t m_povaWait = 0;\n    uint32_t m_povaPolls = 0;')
s=open(R+Q).read(); k=s.index('namespace dxvk {')
s=s[:k]+'''#include <windows.h>

namespace dxvk::pova {
  // Sleep() redondea a 1 ms; NtDelayExecution admite fracciones
  void rest(int us) {
    using Delay = LONG (WINAPI*)(BOOLEAN, LARGE_INTEGER*);
    static const Delay delay = reinterpret_cast<Delay>(reinterpret_cast<void*>(
      GetProcAddress(GetModuleHandleA("ntdll.dll"), "NtDelayExecution")));
    LARGE_INTEGER t; t.QuadPart = -10ll * us;
    if (delay) delay(FALSE, &t); else Sleep(1);
  }
}

'''+s[k:]; open(R+Q,'w').write(s)

# --- recordar resultados de oclusión ---
import shutil
shutil.copy('../d3d9_pova_occlusion.h',R+'d3d9/d3d9_pova_occlusion.h')
QH='d3d9/d3d9_query.h'
s=open(R+QH).read(); assert s.count('#pragma once')==1; open(R+QH,'w').write(s.replace('#pragma once','#pragma once\n\n#include "d3d9_pova_occlusion.h"'))
s=open(R+VH).read(); s=s.replace('#include "d3d9_adapter.h"','#include "d3d9_adapter.h"\n#include "d3d9_pova_occlusion.h"',1) if '#include "d3d9_adapter.h"' in s else '#pragma once\n#include "d3d9_pova_occlusion.h"\n'+s.replace('#pragma once','',1)
open(R+VH,'w').write(s)
sub(VH,'    void PovaNextFrame() { m_povaFrame++; }','''    void PovaNextFrame() {
      m_povaFrame++;
      m_povaMemory.collect();
      if (!(m_povaFrame % 64)) m_povaMemory.prune(m_povaFrame);
    }

    // Consultas de oclusión con memoria: cada emisión lleva su propia consulta de GPU
    Rc<PovaOcclusionQuery> PovaBeginOcclusion();
    void PovaEndOcclusion(D3D9Query* pQuery, const Rc<PovaOcclusionQuery>& Query);
    bool PovaRecallOcclusion(const Rc<PovaOcclusionQuery>& Query, uint32_t& Samples);
    void PovaRecordBoxes(const void* pVertices, UINT NumVertices, UINT Stride);

    Rc<PovaOcclusionQuery> m_povaQuery;
    PovaOcclusionMemory    m_povaMemory;''')
sub(V,'  void D3D9DeviceEx::End(D3D9Query* pQuery) {','''  Rc<PovaOcclusionQuery> D3D9DeviceEx::PovaBeginOcclusion() {
    D3D9DeviceLock lock = LockDevice();

    m_povaQuery = new PovaOcclusionQuery();
    m_povaQuery->gpu = m_dxvkDevice->createGpuQuery(VK_QUERY_TYPE_OCCLUSION, VK_QUERY_CONTROL_PRECISE_BIT, 0);
    m_povaQuery->frame = m_povaFrame;

    EmitCs([cQuery = m_povaQuery] (DxvkContext* ctx) {
      ctx->beginQuery(cQuery->gpu);
    });
    return m_povaQuery;
  }


  void D3D9DeviceEx::PovaEndOcclusion(D3D9Query* pQuery, const Rc<PovaOcclusionQuery>& Query) {
    D3D9DeviceLock lock = LockDevice();

    EmitCs([cQuery = Query] (DxvkContext* ctx) {
      ctx->endQuery(cQuery->gpu);
      cQuery->ended = true;
    });

    m_povaQuery = nullptr;
    m_povaMemory.track(Query);

    pQuery->NotifyEnd();
    if (pQuery->IsStalling())
      FlushImplicit(FALSE);
  }


  bool D3D9DeviceEx::PovaRecallOcclusion(const Rc<PovaOcclusionQuery>& Query, uint32_t& Samples) {
    D3D9DeviceLock lock = LockDevice();

    switch (m_povaMemory.recall(*Query, m_povaFrame, Samples)) {
      case PovaOcclusionMemory::Answer::Known:        pova::occKnown++; return true;
      case PovaOcclusionMemory::Answer::New:          pova::occNew++;   return true;
      case PovaOcclusionMemory::Answer::Unrecognized: break;
    }
    return false;
  }


  void D3D9DeviceEx::PovaRecordBoxes(const void* pVertices, UINT NumVertices, UINT Stride) {
    if (NumVertices % 8 || Stride < sizeof(float) * 3)
      return;

    // Unreal 3 manda las cajas relativas a la cámara; c5 es ese desplazamiento
    const auto& offset = m_state.vsConsts.fConsts[5];
    auto vertex = [&] (UINT i) {
      return reinterpret_cast<const float*>(reinterpret_cast<const char*>(pVertices) + i * Stride);
    };

    for (UINT first = 0; first < NumVertices; first += 8) {
      PovaBox box;
      for (int k = 0; k < 3; k++) {
        box.lo[k] = box.hi[k] = vertex(first)[k];
        for (UINT i = 1; i < 8; i++) {
          box.lo[k] = std::min(box.lo[k], vertex(first + i)[k]);
          box.hi[k] = std::max(box.hi[k], vertex(first + i)[k]);
        }
        box.lo[k] -= offset[k];
        box.hi[k] -= offset[k];
      }
      m_povaQuery->boxes.push_back(box);
    }
    m_povaQuery->boxed++;
  }


  void D3D9DeviceEx::End(D3D9Query* pQuery) {''')
s=open(R+V).read(); a='  void D3D9DeviceEx::PrepareDraw(D3DPRIMITIVETYPE PrimitiveType) {\n'; assert s.count(a)==1
s=s.replace(a,a+'    if (m_povaQuery != nullptr)\n      m_povaQuery->draws++;\n\n')
k=s.index('HRESULT STDMETHODCALLTYPE D3D9DeviceEx::DrawIndexedPrimitiveUP('); k=s.index('    PrepareDraw(PrimitiveType);',k)
s=s[:k]+'    if (m_povaQuery != nullptr)\n      PovaRecordBoxes(pVertexStreamZeroData, MinVertexIndex + NumVertices, VertexStreamZeroStride);\n\n'+s[k:]
open(R+V,'w').write(s)
sub(QH,'    int64_t m_povaWait = 0;','    Rc<PovaOcclusionQuery> m_povaQuery;\n    int64_t m_povaWait = 0;')
s=open(R+Q).read()
a='''        if (m_state == D3D9_VK_QUERY_BEGUN && QueryEndable(m_queryType))
          m_parent->End(this);

        m_parent->Begin(this);
'''; assert s.count(a)==1
s=s.replace(a,'''        if (m_queryType == D3DQUERYTYPE_OCCLUSION) {
          if (m_povaQuery != nullptr && m_state == D3D9_VK_QUERY_BEGUN)
            m_parent->PovaEndOcclusion(this, m_povaQuery);
          m_povaQuery = m_parent->PovaBeginOcclusion();
          m_povaWait  = 0;
          m_state     = D3D9_VK_QUERY_BEGUN;
          return D3D_OK;
        }

'''+a)
a='''      if (QueryEndable(m_queryType)) {
        if (m_state != D3D9_VK_QUERY_BEGUN'''; assert s.count(a)==1
s=s.replace(a,'''      if (m_queryType == D3DQUERYTYPE_OCCLUSION) {
        if (m_state != D3D9_VK_QUERY_BEGUN)
          m_povaQuery = m_parent->PovaBeginOcclusion();
        m_parent->PovaEndOcclusion(this, m_povaQuery);
        m_state = D3D9_VK_QUERY_ENDED;
        return D3D_OK;
      }

'''+a)
a='''        DxvkGpuQueryStatus status = m_query[i]->getData(queryData[i]);'''; assert s.count(a)==1
s=s.replace(a,'''        if (m_queryType == D3DQUERYTYPE_OCCLUSION && !m_povaQuery->ended)
          return S_FALSE;

        DxvkGpuQueryStatus status = m_queryType == D3DQUERYTYPE_OCCLUSION
          ? m_povaQuery->gpu->getData(queryData[i])
          : m_query[i]->getData(queryData[i]);''')
a='      if (!m_povaWait) { m_povaWait'; assert s.count(a)==1
s=s.replace(a,'''      if (pova::recuerda && m_queryType == D3DQUERYTYPE_OCCLUSION) {
        uint32_t samples;
        if (m_parent->PovaRecallOcclusion(m_povaQuery, samples)) {
          m_dataCache.Occlusion = samples;
          m_state = D3D9_VK_QUERY_CACHED;
          if (pData && dwSize)
            std::memcpy(pData, &m_dataCache, std::min<DWORD>(dwSize, sizeof(DWORD)));
          return D3D_OK;
        }
        if (!m_povaWait) pova::occWaited++;
      }

'''+a)
open(R+Q,'w').write(s)
s=open(R+C).read(); s=s.replace('"fps=%.1f funde=','"fps=%.1f recuerda=%d recordadas=%.0f nuevas=%.0f esperadas=%.0f duerme=%d funde=').replace('int(pova::funde), int(pova::nocarga)','int(pova::recuerda), double(pova::occKnown.exchange(0)) / frames, double(pova::occNew.exchange(0)) / frames, double(pova::occWaited.exchange(0)) / frames, int(pova::duerme), int(pova::funde), int(pova::nocarga)')
open(R+C,'w').write(s)

# --- diagnóstico: cuánto pasa el juego dentro de cada llamada (solo con POVA_DIAG) ---
import os
if os.environ.get('POVA_DIAG'):
    s=open(R+V).read(); a='D3D9DeviceLock lock = LockDevice();'; print('llamadas cronometradas',s.count(a)); open(R+V,'w').write(s.replace(a,'POVA_API '+a))
    p=R+'d3d9/d3d9_query.cpp'; s=open(p).read(); a='  HRESULT STDMETHODCALLTYPE D3D9Query::GetData('; k=s.index('{',s.index(a))+1; open(p,'w').write(s[:k]+' POVA_API '+s[k:])
    p=R+'d3d9/d3d9_swapchain.cpp'; s=open(p).read(); a='    m_parent->PovaNextFrame();'; assert s.count(a)==1
    s='#include "../util/util_pova.h"\n#include <vector>\n#include <algorithm>\n'+s.replace(a,a+'''
    { static uint32_t frames = 0; static uint64_t t0 = __builtin_ia32_rdtsc(); static int64_t u0 = pova::nowUs();
      if (++frames == 100) {
        double perUs = double(__builtin_ia32_rdtsc() - t0) / double(pova::nowUs() - u0);
        std::vector<pova::ApiStat*> v; uint64_t sum = 0; uint32_t calls = 0;
        for (auto* a = pova::g_apis; a; a = a->next) { v.push_back(a); sum += a->ticks; calls += a->calls; }
        std::sort(v.begin(), v.end(), [] (auto* a, auto* b) { return a->ticks > b->ticks; });
        if (FILE* f = std::fopen("dxvk-api.log", "a")) {
          std::fprintf(f, "cuadro=%.1fms dentro=%.1fms llamadas=%u |", double(pova::nowUs() - u0) / 1e5, double(sum) / perUs / 1e5, calls / 100);
          for (size_t i = 0; i < v.size() && i < 16; i++) std::fprintf(f, " %s %.2fms x%u", v[i]->name, double(v[i]->ticks) / perUs / 1e5, v[i]->calls / 100);
          std::fprintf(f, "\\n"); std::fclose(f);
        }
        for (auto* a : v) { a->ticks = 0; a->calls = 0; }
        frames = 0; t0 = __builtin_ia32_rdtsc(); u0 = pova::nowUs();
      } }''')
    open(p,'w').write(s)

    # cajas de oclusión de 4 cuadros
    s=open(R+V).read()
    s=s.replace('namespace dxvk {','namespace dxvk::pova { FILE* g_box = nullptr; }\nnamespace dxvk {',1)
    k=s.index('HRESULT STDMETHODCALLTYPE D3D9DeviceEx::DrawIndexedPrimitiveUP('); k=s.index('{',k)+1
    s=s[:k]+'''
    if (unlikely(pova::g_box != nullptr)) {
      auto* v = static_cast<const float*>(pVertexStreamZeroData); const auto& c = m_state.vsConsts.fConsts;
      std::fprintf(pova::g_box, "U n=%u s=%u p=%u mask=%x z=%u", NumVertices, VertexStreamZeroStride, PrimitiveCount, unsigned(m_state.renderStates[D3DRS_COLORWRITEENABLE]), unsigned(m_state.renderStates[D3DRS_ZWRITEENABLE]));
      if (NumVertices >= 8 && VertexStreamZeroStride >= 12) for (UINT i = 0; i < NumVertices && i < 24; i++) { auto* q = reinterpret_cast<const float*>(reinterpret_cast<const char*>(v) + i * VertexStreamZeroStride); std::fprintf(pova::g_box, " %.2f,%.2f,%.2f", q[0], q[1], q[2]); }
      std::fprintf(pova::g_box, " |"); for (int i = 0; i < 8; i++) std::fprintf(pova::g_box, " (%.2f %.2f %.2f %.2f)", c[i].x, c[i].y, c[i].z, c[i].w);
      std::fprintf(pova::g_box, "\\n");
    }
'''+s[k:]; open(R+V,'w').write(s)
    s=open(R+Q).read(); s=s.replace('namespace dxvk::pova {','namespace dxvk::pova {\n  extern FILE* g_box;',1)
    a='  HRESULT STDMETHODCALLTYPE D3D9Query::Issue(DWORD dwIssueFlags) {'; assert s.count(a)==1
    s=s.replace(a,a+'''
    if (unlikely(pova::g_box != nullptr)) std::fprintf(pova::g_box, "Q %p %s t%d\\n", static_cast<void*>(this), dwIssueFlags == D3DISSUE_BEGIN ? "ini" : "fin", int(m_queryType));
''')
    a='    HRESULT hr = this->GetQueryData(pData, dwSize);'; assert s.count(a)==1
    s=s.replace(a,a+'''
    if (unlikely(pova::g_box != nullptr && hr == S_OK)) std::fprintf(pova::g_box, "R %p t%d %u espera=%lld\\n", static_cast<void*>(this), int(m_queryType), unsigned(m_dataCache.Occlusion), m_povaWait ? (long long)(pova::nowUs() - m_povaWait) : 0ll);
'''); open(R+Q,'w').write(s)
    p=R+'d3d9/d3d9_swapchain.cpp'; s=open(p).read(); a='    m_parent->PovaNextFrame();'
    s=s.replace('namespace dxvk {','namespace dxvk::pova { extern FILE* g_box; }\nnamespace dxvk {',1).replace(a,a+'''
    { static int last = 0, left = 0;
      if (pova::g_box) { std::fprintf(pova::g_box, "=== cuadro %lld\\n", (long long)pova::nowUs()); if (--left <= 0) { std::fclose(pova::g_box); pova::g_box = nullptr; } }
      else if (pova::cajas != last) { last = pova::cajas; if (last) { pova::g_box = std::fopen("dxvk-cajas.log", "w"); left = 5; } } }''',1); open(p,'w').write(s)
