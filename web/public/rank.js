'use strict';
/*
 * Order the Play on list the way a casting menu does: the output you are
 * using stays first, then the ones you actually pick, most often and most
 * recently, across the last 32 explicit choices. Discovery order is only
 * the tie-break, so a scan cannot shuffle a television you use every night.
 */
(function (root, factory) {
  var api = factory();
  if (typeof module === 'object' && module.exports) module.exports = api;
  else root.NastvRank = api;
})(typeof globalThis !== 'undefined' ? globalThis : this, function () {
  var HISTORY = 32;

  function remember(history, id) {
    var next = [];
    var src = history || [];
    for (var i = 0; i < src.length; i++) {
      if (typeof src[i] === 'string' && src[i]) next.push(src[i]);
    }
    if (id) next.push(String(id));
    if (next.length > HISTORY) next = next.slice(next.length - HISTORY);
    return next;
  }

  function rankOutputs(items, history, activeId) {
    var freq = Object.create(null);
    var recent = Object.create(null);
    var src = history || [];
    for (var i = 0; i < src.length; i++) {
      var id = src[i];
      if (!id) continue;
      freq[id] = (freq[id] || 0) + 1;
      recent[id] = i;
    }
    var decorated = [];
    for (var n = 0; n < items.length; n++) decorated.push({ item: items[n], index: n });
    decorated.sort(function (a, b) {
      var aActive = a.item.id === activeId;
      var bActive = b.item.id === activeId;
      if (aActive !== bActive) return aActive ? -1 : 1;
      var df = (freq[b.item.id] || 0) - (freq[a.item.id] || 0);
      if (df) return df;
      var ar = recent[a.item.id];
      var br = recent[b.item.id];
      var dr = (br == null ? -1 : br) - (ar == null ? -1 : ar);
      if (dr) return dr;
      return a.index - b.index;
    });
    var out = [];
    for (var k = 0; k < decorated.length; k++) out.push(decorated[k].item);
    return out;
  }

  return { remember: remember, rankOutputs: rankOutputs, HISTORY: HISTORY };
});
