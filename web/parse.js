'use strict';
/*
 * Offline filename parser. No network, no packages.
 * A .nfo or .json sidecar still wins when mergeMeta is given one.
 * Junk (sample clips and system folders) is left out of Movies and Shows.
 */

const JUNK_DIRS = new Set([
  '$recycle.bin',
  '@eadir',
  '@recycle',
  '.trash',
  '.trash-1000',
  '.trashes',
  'system volume information',
  '#recycle',
  'recycler',
  'sample',
  'samples',
]);

const SKIP_SHOW_DIRS = new Set([
  'movies', 'movie', 'films', 'film', 'video', 'videos',
  'tv', 'shows', 'show', 'series', 'tv shows', 'television',
]);

const TAGS = new Set([
  '1080p', '720p', '2160p', '480p', '576p', '4320p', '4k', '8k', 'uhd', 'fhd', 'hd', 'sd',
  'x264', 'x265', 'h264', 'h265', 'hevc', 'avc', 'xvid', 'divx', 'av1', 'vp9',
  'aac', 'ac3', 'eac3', 'ddp', 'dd', 'dts', 'dtshd', 'truehd', 'atmos', 'flac', 'mp3', 'opus',
  'web', 'webdl', 'webrip', 'bluray', 'bdrip', 'brrip', 'dvdrip', 'dvd', 'hdtv', 'hdrip',
  'pdtv', 'sdtv', 'remux', 'proper', 'repack', 'limited', 'internal', 'extended', 'unrated',
  'theatrical', 'complete', 'retail', 'rerip', 'hdr', 'hdr10', 'hdr10plus', 'dv', 'dolby',
  'vision', '10bit', '8bit', 'multi', 'dual', 'subs', 'subbed', 'dubbed',
  'amzn', 'nf', 'dsnp', 'hmax', 'atvp', 'yts', 'rarbg', 'etrg', 'sample',
  '5.1', '7.1', '2.0',
]);

function segments(rel) {
  return String(rel || '').replace(/\\/g, '/').split('/').filter(Boolean);
}

function stemOf(name) {
  const base = segments(name).pop() || '';
  const dot = base.lastIndexOf('.');
  return dot > 0 ? base.slice(0, dot) : base;
}

function tokensOf(stem) {
  return String(stem || '').toLowerCase().split(/[^a-z0-9]+/).filter(Boolean);
}

function isJunk(rel) {
  const parts = segments(rel);
  for (const part of parts) {
    if (JUNK_DIRS.has(part.toLowerCase())) return true;
  }
  const stem = stemOf(parts[parts.length - 1] || '');
  return tokensOf(stem).includes('sample');
}

function prepare(s) {
  return String(s || '')
    .replace(/[._]+/g, ' ')
    .replace(/\bweb[\s-]?dl\b/ig, ' ')
    .replace(/\bweb[\s-]?rip\b/ig, ' ')
    .replace(/\bblu[\s-]?ray\b/ig, ' ')
    .replace(/\bbd[\s-]?rip\b/ig, ' ')
    .replace(/\bbr[\s-]?rip\b/ig, ' ')
    .replace(/\bdvd[\s-]?rip\b/ig, ' ')
    .replace(/\bh[\s.]?264\b/ig, ' ')
    .replace(/\bh[\s.]?265\b/ig, ' ')
    .replace(/\bdts[\s-]?hd(?:[\s-]?ma)?\b/ig, ' ')
    .replace(/\b(?:10|8)[\s-]?bit\b/ig, ' ')
    .replace(/\bhdr[\s-]?10(?:[\s-]?plus)?\b/ig, ' ')
    .replace(/\b(?:ddp|dd)(?:[\s.]?5[\s.]1)?\b/ig, ' ')
    .replace(/\b[257]\.1\b/g, ' ')
    .replace(/[\[\]{}()]/g, ' ');
}

function cleanTitle(s) {
  const words = prepare(s).split(/\s+/).filter(Boolean);
  const kept = [];
  for (const word of words) {
    const low = word.toLowerCase().replace(/[^a-z0-9.]+/g, '');
    if (!low || TAGS.has(low) || /^\d{3,4}p$/.test(low)) continue;
    const trimmed = word.replace(/^[^A-Za-z0-9]+|[^A-Za-z0-9]+$/g, '');
    if (trimmed) kept.push(trimmed);
  }
  return kept.join(' ').replace(/\s+/g, ' ').trim();
}

function takeParenYear(text) {
  const m = /[([]((?:19|20)\d{2})[)\]]/.exec(text);
  if (!m) return { year: null, rest: text };
  const rest = text.slice(0, m.index) + ' ' + text.slice(m.index + m[0].length);
  return { year: Number(m[1]), rest };
}

function takeTokenYear(text) {
  const m = /(?:^|[._\s-])((?:19|20)\d{2})(?=$|[._\s-])/.exec(text);
  if (!m) return { year: null, rest: text };
  const at = m.index + (m[0].length - m[1].length);
  const rest = text.slice(0, at) + ' ' + text.slice(at + m[1].length);
  return { year: Number(m[1]), rest };
}

function folderHint(dir) {
  let season = null;
  const showParts = [];
  for (const part of segments(dir)) {
    const low = part.toLowerCase();
    if (JUNK_DIRS.has(low)) return { junk: true, season: null, show: '' };
    if (low === 'specials' || low === 'special') {
      season = 0;
      continue;
    }
    const named = /^(?:season|s)\s*(\d{1,2})$/i.exec(part.trim());
    if (named) {
      season = Number(named[1]);
      continue;
    }
    if (SKIP_SHOW_DIRS.has(low)) continue;
    const cleaned = cleanTitle(part);
    if (cleaned) showParts.push(cleaned);
  }
  return { junk: false, season, show: showParts.join(' ').trim() };
}

function blank(extra) {
  return Object.assign({
    junk: false,
    title: '',
    episodeTitle: '',
    year: null,
    show: '',
    season: null,
    episode: null,
  }, extra || {});
}

function parseName(filename, dir) {
  const rel = segments(dir).concat(segments(filename)).join('/');
  if (isJunk(rel)) return blank({ junk: true });
  const folder = folderHint(dir);
  if (folder.junk) return blank({ junk: true });

  let work = stemOf(filename);
  let year = null;
  const paren = takeParenYear(work);
  if (paren.year != null) {
    year = paren.year;
    work = paren.rest;
  }

  let season = null;
  let episode = null;
  let showRaw = '';
  let titleRaw = '';
  const se = /s(\d{1,2})[.\s_-]*e(\d{1,3})/i.exec(work);
  const byX = /(?:^|[^A-Za-z0-9])(\d{1,2})x(\d{2})(?!\d)/i.exec(work);
  const seasonWord = /season\s+(\d{1,2})/i.exec(work);
  const episodeWord = /episode\s+(\d{1,3})/i.exec(work);

  let patterned = false;
  if (se) {
    patterned = true;
    season = Number(se[1]);
    episode = Number(se[2]);
    showRaw = work.slice(0, se.index);
    titleRaw = work.slice(se.index + se[0].length).replace(/^[.\s_-]*e\d{1,3}/i, '');
  } else if (byX && Number(byX[1]) <= 50) {
    patterned = true;
    season = Number(byX[1]);
    episode = Number(byX[2]);
    showRaw = work.slice(0, byX.index);
    titleRaw = work.slice(byX.index + byX[0].length);
  } else if (seasonWord || episodeWord) {
    patterned = true;
    if (seasonWord) season = Number(seasonWord[1]);
    if (episodeWord) episode = Number(episodeWord[1]);
    const cuts = [];
    if (seasonWord) cuts.push(seasonWord.index);
    if (episodeWord) cuts.push(episodeWord.index);
    showRaw = work.slice(0, Math.min.apply(null, cuts));
    let end = 0;
    if (seasonWord) end = Math.max(end, seasonWord.index + seasonWord[0].length);
    if (episodeWord) end = Math.max(end, episodeWord.index + episodeWord[0].length);
    titleRaw = work.slice(end);
  }

  if (season == null && folder.season != null) season = folder.season;
  if (year == null) {
    const tokenYear = takeTokenYear(showRaw || work);
    if (tokenYear.year != null) {
      year = tokenYear.year;
      if (showRaw) showRaw = tokenYear.rest;
      else work = tokenYear.rest;
    } else if (!showRaw) {
      const whole = takeTokenYear(work);
      if (whole.year != null) {
        year = whole.year;
        work = whole.rest;
      }
    }
  }

  const episodeTitle = cleanTitle(titleRaw);
  let show = cleanTitle(showRaw);
  if (!show) show = folder.show;
  const isEpisode = season != null && (episode != null || season === 0);
  let title = '';
  if (isEpisode) {
    title = episodeTitle;
    if (!title && !patterned) title = cleanTitle(work);
  } else if (episode == null) {
    title = cleanTitle(work);
    season = null;
  }

  return blank({
    title,
    episodeTitle: isEpisode ? (episodeTitle || title) : '',
    year,
    show: isEpisode ? show : '',
    season: isEpisode ? season : null,
    episode: isEpisode ? episode : episode,
  });
}

function mergeMeta(parsed, sidecar, folderShow) {
  const parsedSafe = parsed || blank({ junk: true });
  if (parsedSafe.junk) return blank({ junk: true });
  const side = sidecar && typeof sidecar === 'object' ? sidecar : {};
  const season = side.season != null ? side.season : parsedSafe.season;
  const episode = side.episode != null ? side.episode : parsedSafe.episode;
  const year = side.year != null ? side.year : parsedSafe.year;
  let show = side.show || '';
  if (!show && folderShow) show = String(folderShow);
  if (!show) show = parsedSafe.show || '';
  const episodic = season != null && (episode != null || season === 0);
  if (!episodic) show = side.show || '';
  let title = side.title || '';
  if (!title) {
    if (episodic) title = parsedSafe.episodeTitle || parsedSafe.title || '';
    else title = parsedSafe.title || '';
  }
  return {
    junk: false,
    title,
    episodeTitle: side.title && episodic ? side.title : (parsedSafe.episodeTitle || ''),
    year: year == null ? null : year,
    show: episodic ? show : (side.show || ''),
    season: season == null ? null : season,
    episode: episode == null ? null : episode,
    plot: side.plot || '',
  };
}

function seasonLabel(season) {
  return season === 0 ? 'Specials' : 'Season ' + season;
}

function groupLibrary(items) {
  const movies = [];
  const shows = new Map();
  for (const item of items || []) {
    const meta = item.meta || item;
    if (!meta || meta.junk) continue;
    const episodic = meta.show && meta.season != null && (meta.episode != null || meta.season === 0);
    if (episodic) {
      const key = String(meta.show).toLowerCase();
      let show = shows.get(key);
      if (!show) {
        show = { title: meta.show, seasons: new Map() };
        shows.set(key, show);
      }
      let bucket = show.seasons.get(meta.season);
      if (!bucket) {
        bucket = { season: meta.season, label: seasonLabel(meta.season), episodes: [] };
        show.seasons.set(meta.season, bucket);
      }
      const epTitle = meta.title || (meta.episode != null ? 'Episode ' + meta.episode : item.name || '');
      bucket.episodes.push({
        episode: meta.episode == null ? null : meta.episode,
        title: epTitle,
        year: meta.year == null ? null : meta.year,
        name: item.name || '',
        path: item.path || '',
        id: item.id || '',
      });
    } else {
      movies.push({
        title: meta.title || item.name || '',
        year: meta.year == null ? null : meta.year,
        name: item.name || '',
        path: item.path || '',
        id: item.id || '',
      });
    }
  }
  const byTitle = (a, b) => String(a.title).toLowerCase() < String(b.title).toLowerCase() ? -1 : (a.title === b.title ? 0 : 1);
  movies.sort(byTitle);
  const showList = Array.from(shows.values());
  showList.sort(byTitle);
  for (const show of showList) {
    const seasons = Array.from(show.seasons.values());
    seasons.sort((a, b) => a.season - b.season);
    for (const season of seasons) {
      season.episodes.sort((a, b) => {
        if (a.episode == null && b.episode == null) return byTitle(a, b);
        if (a.episode == null) return 1;
        if (b.episode == null) return -1;
        if (a.episode !== b.episode) return a.episode - b.episode;
        return byTitle(a, b);
      });
    }
    show.seasons = seasons;
  }
  return { movies, shows: showList };
}

module.exports = {
  isJunk,
  parseName,
  mergeMeta,
  groupLibrary,
  cleanTitle,
  seasonLabel,
};
