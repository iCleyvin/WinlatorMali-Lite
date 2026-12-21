#pragma once
// Ajustes para GPUs por mosaicos (Mali). Se leen de dxvk-pova.cfg, junto al .exe, y se
// pueden cambiar con el juego en marcha: "flush=0 area=1 event=0 occ=0 stats=0".
#include <atomic>
#include <chrono>
#include <cstdint>
#include <cstdio>
#include <cstring>

namespace dxvk::pova {
  inline std::atomic<int> flushUs { 0 };  // >0: agrupa envíos hasta esos microsegundos
  inline std::atomic<int> area    { 0 };  // recarga solo el recorte activo
  inline std::atomic<int> event   { 0 };  // no espera a las consultas EVENT
  inline std::atomic<int> occ     { 0 };  // oclusión pendiente = visible
  inline std::atomic<int> stats   { 0 };
  inline std::atomic<bool> vtf    { false };  // el juego lee imágenes dibujadas desde la geometría: sin solape
  inline std::atomic<int> solapa  { 1 };  // deja preparar geometría mientras se pinta el pase anterior
  inline std::atomic<int> funde   { 1 };  // no suelta la imagen de color por apagar un momento su escritura
  inline std::atomic<int> nocarga { 0 };  // no recarga la imagen si el primer dibujo la cubre entera (por juego)
  inline std::atomic<int> duerme  { 500 };  // microsegundos que cede el hilo que insiste en una consulta pendiente
  inline std::atomic<int> recuerda { 1 };  // consulta de oclusión pendiente: usa la última respuesta de esa caja
  inline std::atomic<uint32_t> occKnown { 0 }, occNew { 0 }, occWaited { 0 };
  inline std::atomic<int> cajas   { 0 };  // diagnóstico: apunta las consultas de oclusión de unos cuadros
  inline std::atomic<int> traza   { 0 };  // >0: apunta los pases de un cuadro al cambiar de valor

#ifdef POVA_DIAG
  // Cronómetro de las llamadas del juego a D3D9 (solo en la versión de diagnóstico)
  struct ApiStat { const char* name; ApiStat* next; uint64_t ticks = 0; uint32_t calls = 0; explicit ApiStat(const char* n); };
  inline ApiStat* g_apis = nullptr;
  inline int      g_apiDepth = 0;
  inline ApiStat::ApiStat(const char* n) : name(n), next(g_apis) { g_apis = this; }
  struct ApiTimer {
    ApiStat& s; uint64_t t;
    explicit ApiTimer(ApiStat& st) : s(st), t(__builtin_ia32_rdtsc()) { g_apiDepth++; }
    ~ApiTimer() { if (!--g_apiDepth) { s.ticks += __builtin_ia32_rdtsc() - t; s.calls++; } }
  };
  #define POVA_API static pova::ApiStat povaStat(__func__); pova::ApiTimer povaTimer(povaStat);
#else
  #define POVA_API
#endif

  inline std::atomic<uint64_t> waitEventUs { 0 }, waitOccUs { 0 }, fakeEvent { 0 }, fakeOcc { 0 };

  inline int64_t nowUs() {
    return std::chrono::duration_cast<std::chrono::microseconds>(
      std::chrono::steady_clock::now().time_since_epoch()).count();
  }

  void rest(int us);

  inline void reload() {
    FILE* f = std::fopen("dxvk-pova.cfg", "r");
    if (!f) return;
    char key[32]; int value;
    while (std::fscanf(f, " %31[a-z]=%d", key, &value) == 2) {
      if (!std::strcmp(key, "flush")) flushUs = value;
      if (!std::strcmp(key, "area"))  area    = value;
      if (!std::strcmp(key, "event")) event   = value;
      if (!std::strcmp(key, "occ"))   occ     = value;
      if (!std::strcmp(key, "stats")) stats   = value;
      if (!std::strcmp(key, "solapa")) solapa = value;
      if (!std::strcmp(key, "traza")) traza   = value;
      if (!std::strcmp(key, "duerme")) duerme = value;
      if (!std::strcmp(key, "cajas")) cajas   = value;
      if (!std::strcmp(key, "recuerda")) recuerda = value;
      if (!std::strcmp(key, "funde")) funde   = value;
      if (!std::strcmp(key, "nocarga")) nocarga = value;
    }
    std::fclose(f);
  }
}
