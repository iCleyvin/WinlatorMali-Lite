#pragma once
// Recuerda el último resultado de cada caja de oclusión para no parar el hilo de dibujo
// esperando a la GPU. Las cajas llegan por DrawIndexedPrimitiveUP, 8 vértices cada una.
#include <array>
#include <atomic>
#include <cmath>
#include <deque>
#include <unordered_map>
#include <vector>
#include "../dxvk/dxvk_device.h"
#include "../util/util_pova.h"

namespace dxvk {

  struct PovaBox {
    std::array<float, 3> lo, hi;

    bool matches(const PovaBox& o) const {
      constexpr float Tolerance = 2.0f;
      for (int k = 0; k < 3; k++) {
        if (std::abs(lo[k] - o.lo[k]) > Tolerance || std::abs(hi[k] - o.hi[k]) > Tolerance)
          return false;
      }
      return true;
    }
  };

  struct PovaOcclusionQuery : public RcObject {
    Rc<DxvkGpuQuery>     gpu;
    std::vector<PovaBox> boxes;
    uint32_t             draws   = 0;  // dibujos dentro de la consulta
    uint32_t             boxed   = 0;  // los que son cajas reconocibles
    uint32_t             frame   = 0;
    std::atomic<bool>    ended   = { false };

    bool recognizable() const { return !boxes.empty() && draws == boxed; }
  };

  class PovaOcclusionMemory {
    static constexpr float    CellSize  = 16.0f;
    static constexpr uint32_t MaxAge    = 6;
    static constexpr uint32_t AssumeVisible = 0x4000;
  public:
    enum class Answer { Known, New, Unrecognized };

    void track(Rc<PovaOcclusionQuery> query) {
      m_pending.push_back(std::move(query));
    }

    // Recoge, en orden, lo que la GPU ya haya terminado
    void collect() {
      while (!m_pending.empty()) {
        const auto& query = m_pending.front();
        if (!query->ended)
          return;

        DxvkQueryData data;
        auto status = query->gpu->getData(data);
        if (status == DxvkGpuQueryStatus::Pending)
          return;

        if (status == DxvkGpuQueryStatus::Available && query->recognizable())
          remember(*query, uint32_t(data.occlusion.samplesPassed));
        m_pending.pop_front();
      }
    }

    Answer recall(const PovaOcclusionQuery& query, uint32_t frame, uint32_t& samples) {
      if (!query.recognizable())
        return Answer::Unrecognized;

      samples = 0;
      for (const auto& box : query.boxes) {
        const Entry* entry = find(box);
        if (!entry || frame - entry->frame > MaxAge) {
          samples = AssumeVisible;
          return Answer::New;
        }
        samples += entry->samples;
      }
      return Answer::Known;
    }

    void prune(uint32_t frame) {
      for (auto i = m_entries.begin(); i != m_entries.end(); )
        i = frame - i->second.frame > MaxAge ? m_entries.erase(i) : std::next(i);
    }

  private:
    struct Entry { PovaBox box; uint32_t samples; uint32_t frame; };

    std::deque<Rc<PovaOcclusionQuery>>        m_pending;
    std::unordered_multimap<uint64_t, Entry>  m_entries;

    static uint64_t cell(const PovaBox& box, int corner) {
      uint64_t key = 0;
      for (int k = 0; k < 3; k++) {
        float shift = (corner >> k) & 1 ? 2.0f : -2.0f;
        auto  c = int64_t(std::floor((0.5f * (box.lo[k] + box.hi[k]) + shift) / CellSize));
        key = (key << 21) | (uint64_t(c) & 0x1fffff);
      }
      return key;
    }

    Entry* find(const PovaBox& box) {
      uint64_t last = ~0ull;
      for (int corner = 0; corner < 8; corner++) {
        uint64_t key = cell(box, corner);
        if (key == last) continue;
        last = key;
        auto range = m_entries.equal_range(key);
        for (auto i = range.first; i != range.second; ++i) {
          if (i->second.box.matches(box)) return &i->second;
        }
      }
      return nullptr;
    }

    void remember(const PovaOcclusionQuery& query, uint32_t samples) {
      for (const auto& box : query.boxes) {
        if (Entry* entry = find(box))
          *entry = Entry { entry->box, samples, query.frame };
        else
          m_entries.emplace(cell(box, 7), Entry { box, samples, query.frame });
      }
    }
  };

}
