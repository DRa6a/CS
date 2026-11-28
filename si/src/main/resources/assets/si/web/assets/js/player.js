/* ============================================================
   点歌台 · 本机网页播放器
   只在歌曲带真实 http(s) 直链时播放；拿不到直链就明确失败，
   不再用合成音假装播放。
   ============================================================ */
(function () {
  'use strict';
  var SI = window.SI;

  var st = {
    song: null, playing: false, elapsed: 0, duration: 240000,
    source: '', reason: '', volume: .7, error: ''
  };
  var audio = null;
  var timer = null, startedAt = 0, baseElapsed = 0;

  SI.webPlayerState = function () { return Object.assign({}, st); };
  function emit() { SI.emit('web-player', Object.assign({}, st)); }

  function tick() {
    if (!st.playing) return;
    /* 有真实音频时以 audio.currentTime 为准，进度条不会和听到的声音错开；
       没有音频对象（还没开始播）才用本地计时。 */
    if (audio && audio.src && isFinite(audio.currentTime) && !audio.paused) {
      st.elapsed = Math.round(audio.currentTime * 1000);
      baseElapsed = st.elapsed; startedAt = Date.now();
    } else {
      st.elapsed = baseElapsed + (Date.now() - startedAt);
    }
    if (st.elapsed >= st.duration) {
      st.elapsed = st.duration;
      stopAll();
    }
    emit();
  }
  function startTimer() {
    if (timer) clearInterval(timer);
    startedAt = Date.now();
    timer = setInterval(tick, 500);
  }
  function stopTimer() { if (timer) { clearInterval(timer); timer = null; } }

  function ensureAudio() {
    if (audio) return audio;
    audio = new Audio();
    audio.preload = 'auto';
    audio.addEventListener('ended', function () { stopAll(); emit(); });
    /* 直链歌曲进来时没有时长，读到元数据后换成真实时长 */
    audio.addEventListener('loadedmetadata', function () {
      if (isFinite(audio.duration) && audio.duration > 0) st.duration = Math.round(audio.duration * 1000);
      emit();
    });
    audio.addEventListener('error', function () {
      if (!st.playing) return;
      st.playing = false;
      st.error = '这首没有可播放的直链';
      stopTimer();
      emit();
    });
    return audio;
  }

  function urlStart(url) {
    try {
      var a = ensureAudio();
      a.volume = st.volume;
      a.src = url;
      var p = a.play();
      if (p && p.catch) p.catch(function () {
        st.playing = false;
        st.error = '浏览器没能播放这首（直链可能失效或需要登录）';
        stopTimer();
        emit();
      });
      return true;
    } catch (e) {
      return false;
    }
  }
  function urlPause() { if (audio) { try { audio.pause(); } catch (e) {} } }
  function urlResume() {
    if (!audio || !audio.src) return false;
    var p = audio.play();
    if (p && p.catch) p.catch(function () {
      st.playing = false;
      st.error = '浏览器没能继续播放';
      stopTimer();
      emit();
    });
    return true;
  }
  function stopAll() {
    urlPause();
    stopTimer();
    st.playing = false;
  }

  SI.webPlay = function (song, reason) {
    if (!song) return false;
    stopAll();
    st.song = {
      name: song.name || song.title || '未知歌曲',
      artist: song.artist || '', album: song.album || '',
      cover: song.cover || '', url: song.url || ''
    };
    st.duration = Number(song.duration) || 240000;
    st.elapsed = 0; baseElapsed = 0; st.error = '';
    st.reason = reason || '';
    st.source = reason || '本机播放';

    if (!song.url || !/^https?:\/\//i.test(song.url)) {
      st.playing = false;
      st.error = '这首没有可播放的直链';
      emit();
      return false;
    }
    st.source = '本机播放 · 音频直链';
    if (urlStart(song.url)) {
      st.playing = true;
      startTimer();
    } else {
      st.playing = false;
      st.error = '浏览器不支持音频播放';
    }
    emit();
    return st.playing;
  };

  SI.webToggle = function () {
    if (!st.song) return false;
    if (st.playing) {
      baseElapsed = st.elapsed;
      stopAll();
    } else if (st.song.url) {
      if (urlResume()) { st.playing = true; startTimer(); }
    }
    emit();
    return st.playing;
  };

  SI.webStop = function () {
    stopAll();
    st.elapsed = 0; baseElapsed = 0;
    if (audio) { try { audio.currentTime = 0; } catch (e) {} }
    emit();
  };

  /**
   * 叉掉本机播放：停掉声音并把状态清干净，
   * 侧栏回到「现在没有歌在放」。和「停止」的区别是连歌都不留了。
   */
  SI.webClear = function () {
    stopAll();
    if (audio) {
      try {
        audio.pause();
        audio.removeAttribute('src');
        audio.load();
      } catch (e) {}
    }
    st.song = null;
    st.playing = false;
    st.elapsed = 0; baseElapsed = 0;
    st.duration = 0;
    st.source = ''; st.reason = ''; st.error = '';
    emit();
    return true;
  };

  SI.webSeek = function (ratio) {
    if (!st.song) return;
    st.elapsed = Math.max(0, Math.min(st.duration, st.duration * Number(ratio || 0)));
    baseElapsed = st.elapsed; startedAt = Date.now();
    if (audio) {
      try { audio.currentTime = st.elapsed / 1000; } catch (e) {}
    }
    emit();
  };

  SI.webVolume = function (v) {
    st.volume = Math.max(0, Math.min(1, Number(v)));
    if (audio) audio.volume = st.volume;
    emit();
  };
})();
