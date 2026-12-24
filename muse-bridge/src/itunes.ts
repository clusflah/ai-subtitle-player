/**
 * 轻量公开曲库检索与补全工具（iTunes Search API，无需 Key）：
 * 供 Meta Muse 在推荐歌曲或创建定时播歌时核验歌名/歌手，并自动补齐高清封面、专辑名、时长和 Apple Music 链接。
 */

export interface MuseSongDto {
  title: string;
  artist: string;
  album: string;
  reason: string;
  coverUrl: string | null;
  appleUrl: string | null;
  durationMs: number;
}

interface ItunesTrackResult {
  trackName?: string;
  artistName?: string;
  collectionName?: string;
  artworkUrl100?: string;
  trackViewUrl?: string;
  trackTimeMillis?: number;
}

function upgradeArtwork(url: string | undefined): string | null {
  if (!url) return null;
  return url.replace(/\/\d+x\d+bb\./i, "/600x600bb.");
}

export async function searchItunesCatalog(
  query: string,
  limit: number = 8,
  country: string = "TW",
): Promise<MuseSongDto[]> {
  const q = query.trim();
  if (!q) return [];
  const safeLimit = Math.min(20, Math.max(1, limit));
  const url = `https://itunes.apple.com/search?media=music&entity=song&country=${encodeURIComponent(country)}&limit=${safeLimit}&term=${encodeURIComponent(q)}`;
  try {
    const resp = await fetch(url, {
      headers: { Accept: "application/json" },
      signal: AbortSignal.timeout(4500),
    });
    if (!resp.ok) return [];
    const data = (await resp.json()) as { results?: ItunesTrackResult[] };
    const out: MuseSongDto[] = [];
    for (const r of data.results ?? []) {
      const title = (r.trackName ?? "").trim();
      const artist = (r.artistName ?? "").trim();
      if (!title) continue;
      out.push({
        title,
        artist,
        album: (r.collectionName ?? "").trim(),
        reason: "",
        coverUrl: upgradeArtwork(r.artworkUrl100),
        appleUrl: r.trackViewUrl?.trim() || null,
        durationMs: Number(r.trackTimeMillis ?? 0) || 0,
      });
    }
    return out;
  } catch {
    return [];
  }
}

/** 并发补全缺失的封面、专辑、时长与 Apple Music 链接（单首超时或失败时原样保留，绝不阻断推荐） */
export async function enrichSongsMetadata(songs: MuseSongDto[]): Promise<MuseSongDto[]> {
  const tasks = songs.map(async (song): Promise<MuseSongDto> => {
    if (song.coverUrl && song.appleUrl && song.durationMs > 0) return song;
    const query = [song.title, song.artist].filter(Boolean).join(" ");
    if (!query) return song;
    const candidates = await searchItunesCatalog(query, 3, "TW");
    const normTitle = song.title.toLowerCase().replace(/\s+/g, "");
    const normArtist = song.artist.toLowerCase().replace(/\s+/g, "");
    const best =
      candidates.find((c) => {
        const ct = c.title.toLowerCase().replace(/\s+/g, "");
        const ca = c.artist.toLowerCase().replace(/\s+/g, "");
        return ct.includes(normTitle) && (!normArtist || ca.includes(normArtist) || normArtist.includes(ca));
      }) ?? candidates[0];
    if (!best) return song;
    return {
      title: song.title,
      artist: song.artist || best.artist,
      album: song.album || best.album,
      reason: song.reason,
      coverUrl: song.coverUrl || best.coverUrl,
      appleUrl: song.appleUrl || best.appleUrl,
      durationMs: song.durationMs > 0 ? song.durationMs : best.durationMs,
    };
  });
  return Promise.all(tasks);
}
