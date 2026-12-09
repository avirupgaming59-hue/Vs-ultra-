(function () {
  'use strict';

  const urlParams = new URLSearchParams(window.location.search);
  const initialWbToken = urlParams.get('wb_token') || '';
  if (initialWbToken && window.history && window.history.replaceState) {
    urlParams.delete('wb_token');
    const qs = urlParams.toString();
    const cleanUrl = window.location.pathname + (qs ? '?' + qs : '');
    window.history.replaceState({}, document.title, cleanUrl);
  }

  const state = {
    wbToken: initialWbToken,
    workspaceInfo: null,
    files: [],
    openTabs: [], // { path, name, language, content, savedContent, cursorOffset }
    activePath: null,
    findCursor: 0,
    cmdHistory: [],
    cmdHistoryIdx: -1,
    modalAction: null,
  };

  const els = {
    wsBadge: document.getElementById('ws-badge'),
    sidebar: document.getElementById('wb-sidebar'),
    btnToggleSidebar: document.getElementById('btn-toggle-sidebar'),
    actExplorer: document.getElementById('act-explorer'),
    actSearch: document.getElementById('act-search'),
    viewExplorer: document.getElementById('view-explorer'),
    viewSearch: document.getElementById('view-search'),
    fileTree: document.getElementById('file-tree'),
    searchInput: document.getElementById('search-input'),
    btnRunSearch: document.getElementById('btn-run-search'),
    searchResults: document.getElementById('search-results'),
    editorTabs: document.getElementById('editor-tabs'),
    editorEmpty: document.getElementById('editor-empty'),
    editorWrapper: document.getElementById('editor-wrapper'),
    editorGutter: document.getElementById('editor-gutter'),
    editorHighlight: document.getElementById('editor-highlight'),
    editorHighlightCode: document.getElementById('editor-highlight-code'),
    editorTextarea: document.getElementById('editor-textarea'),
    findBar: document.getElementById('find-bar'),
    findInput: document.getElementById('find-input'),
    replaceInput: document.getElementById('replace-input'),
    findCount: document.getElementById('find-count'),
    bottomPanel: document.getElementById('wb-bottom-panel'),
    tabTerminal: document.getElementById('tab-terminal'),
    tabPreview: document.getElementById('tab-preview'),
    tabOutput: document.getElementById('tab-output'),
    paneTerminal: document.getElementById('pane-terminal'),
    panePreview: document.getElementById('pane-preview'),
    paneOutput: document.getElementById('pane-output'),
    terminalOutput: document.getElementById('terminal-output'),
    terminalInput: document.getElementById('terminal-input'),
    outputLog: document.getElementById('output-log'),
    previewUrlLabel: document.getElementById('preview-url-label'),
    previewIframe: document.getElementById('preview-iframe'),
    statusApi: document.getElementById('status-api'),
    statusFile: document.getElementById('status-file'),
    statusCursor: document.getElementById('status-cursor'),
    statusLang: document.getElementById('status-lang'),
    statusSaved: document.getElementById('status-saved'),
    modal: document.getElementById('wb-modal'),
    modalTitle: document.getElementById('modal-title'),
    modalInput: document.getElementById('modal-input'),
    modalCancel: document.getElementById('modal-cancel'),
    modalConfirm: document.getElementById('modal-confirm'),
  };

  function logOutput(line) {
    const stamp = new Date().toLocaleTimeString();
    els.outputLog.textContent += `[${stamp}] ${line}\n`;
    els.outputLog.scrollTop = els.outputLog.scrollHeight;
  }

  async function apiFetch(path, opts = {}) {
    const headers = Object.assign({ 'Accept': 'application/json' }, opts.headers || {});
    if (state.wbToken) {
      headers['X-Workbench-Token'] = state.wbToken;
    }
    if (opts.body && !headers['Content-Type']) {
      headers['Content-Type'] = 'application/json; charset=utf-8';
    }
    const resp = await fetch(path, Object.assign({}, opts, { headers, credentials: 'same-origin' }));
    const text = await resp.text();
    let json = null;
    try { json = text ? JSON.parse(text) : {}; } catch (_) { json = { raw: text }; }
    if (!resp.ok) {
      throw new Error((json && json.error) || `HTTP ${resp.status}`);
    }
    return json;
  }

  function escapeHtml(s) {
    return s
      .replace(/&/g, '&amp;')
      .replace(/</g, '&lt;')
      .replace(/>/g, '&gt;');
  }

  function highlightCode(text, lang) {
    let html = escapeHtml(text || '');
    const l = (lang || '').toLowerCase();
    if (l === 'html' || l === 'xml' || l === 'svg') {
      html = html
        .replace(/(&lt;!--[\s\S]*?--&gt;)/g, '<span class="tok-com">$1</span>')
        .replace(/(&lt;\/?)([a-zA-Z0-9:-]+)/g, '$1<span class="tok-tag">$2</span>')
        .replace(/(&quot;[^&]*?&quot;|"[^"]*?")/g, '<span class="tok-str">$1</span>');
      return html + (text.endsWith('\n') ? ' ' : '');
    }
    if (l === 'json') {
      html = html
        .replace(/("(?:\\.|[^"\\])*")(\s*:)/g, '<span class="tok-key">$1</span>$2')
        .replace(/(:\s*)("(?:\\.|[^"\\])*")/g, '$1<span class="tok-str">$2</span>')
        .replace(/\b(true|false|null|\d+(?:\.\d+)?)\b/g, '<span class="tok-num">$1</span>');
      return html + (text.endsWith('\n') ? ' ' : '');
    }
    const kwRegex = /\b(const|let|var|function|return|if|else|for|while|switch|case|break|import|export|from|class|extends|new|async|await|try|catch|throw|val|fun|object|data|package|def|print|true|false|null|None)\b/g;
    html = html
      .replace(/(\/\/[^\n]*|#[^\n]*)/g, '<span class="tok-com">$1</span>')
      .replace(/("(?:\\.|[^"\\])*"|'(?:\\.|[^'\\])*'|`(?:\\.|[^`\\])*`)/g, '<span class="tok-str">$1</span>')
      .replace(kwRegex, '<span class="tok-kw">$1</span>')
      .replace(/\b(\d+(?:\.\d+)?)\b/g, '<span class="tok-num">$1</span>');
    return html + (text.endsWith('\n') ? ' ' : '');
  }

  function shortTag(f) {
    if (f.isDirectory) return 'DIR';
    const ext = (f.name.split('.').pop() || '').toUpperCase();
    return ext.length > 0 && ext.length <= 4 ? ext : 'TXT';
  }

  function renderFileTree() {
    els.fileTree.innerHTML = '';
    if (!state.files.length) {
      const empty = document.createElement('div');
      empty.style.padding = '10px';
      empty.style.color = '#8b949e';
      empty.textContent = '(workspace empty — create a file)';
      els.fileTree.appendChild(empty);
      return;
    }
    state.files.forEach(function (file) {
      const row = document.createElement('div');
      row.className = 'wb-tree-row' + (state.activePath === file.relativePath ? ' active' : '');
      const depth = (file.relativePath.match(/\//g) || []).length;
      row.style.paddingLeft = (8 + Math.min(depth, 4) * 12) + 'px';

      const label = document.createElement('div');
      label.className = 'wb-tree-label';
      const tag = document.createElement('span');
      tag.className = 'wb-lang-tag';
      tag.textContent = shortTag(file);
      const name = document.createElement('span');
      name.className = 'wb-tree-name';
      name.textContent = file.name;
      label.appendChild(tag);
      label.appendChild(name);

      const actions = document.createElement('div');
      actions.className = 'wb-row-actions';
      const renBtn = document.createElement('button');
      renBtn.className = 'wb-row-btn';
      renBtn.title = 'Rename';
      renBtn.textContent = '✎';
      renBtn.onclick = function (e) {
        e.stopPropagation();
        openModal('Rename ' + file.relativePath, file.relativePath, async function (newPath) {
          if (!newPath || newPath === file.relativePath) return;
          await apiFetch('/api/rename', {
            method: 'POST',
            body: JSON.stringify({ from: file.relativePath, to: newPath }),
          });
          const tab = state.openTabs.find(t => t.path === file.relativePath);
          if (tab) {
            tab.path = newPath;
            tab.name = newPath.split('/').pop();
          }
          if (state.activePath === file.relativePath) state.activePath = newPath;
          await refreshFiles();
          renderTabs();
        });
      };

      const delBtn = document.createElement('button');
      delBtn.className = 'wb-row-btn';
      delBtn.title = 'Delete';
      delBtn.textContent = '🗑';
      delBtn.onclick = async function (e) {
        e.stopPropagation();
        await apiFetch('/api/file?path=' + encodeURIComponent(file.relativePath), { method: 'DELETE' });
        closeTab(file.relativePath, true);
        await refreshFiles();
        logOutput('Deleted ' + file.relativePath);
      };

      actions.appendChild(renBtn);
      actions.appendChild(delBtn);
      row.appendChild(label);
      row.appendChild(actions);

      if (!file.isDirectory) {
        row.onclick = function () { openFile(file.relativePath, file.language); };
      }
      els.fileTree.appendChild(row);
    });
  }

  function renderTabs() {
    els.editorTabs.innerHTML = '';
    state.openTabs.forEach(function (tab) {
      const el = document.createElement('div');
      el.className = 'wb-tab' + (tab.path === state.activePath ? ' active' : '');
      const title = document.createElement('span');
      title.textContent = tab.name;
      el.appendChild(title);

      if (tab.content !== tab.savedContent) {
        const dot = document.createElement('span');
        dot.className = 'wb-tab-dirty';
        dot.textContent = '●';
        el.appendChild(dot);
      }

      const close = document.createElement('button');
      close.className = 'wb-tab-close';
      close.textContent = '×';
      close.onclick = function (e) {
        e.stopPropagation();
        closeTab(tab.path);
      };
      el.appendChild(close);
      el.onclick = function () { selectTab(tab.path); };
      els.editorTabs.appendChild(el);
    });
  }

  function updateEditorVisuals() {
    const tab = state.openTabs.find(t => t.path === state.activePath);
    if (!tab) {
      els.editorEmpty.classList.remove('hidden');
      els.editorWrapper.classList.add('hidden');
      els.statusFile.textContent = 'No file';
      els.statusLang.textContent = 'Plain Text';
      els.statusSaved.textContent = 'Ready';
      return;
    }
    els.editorEmpty.classList.add('hidden');
    els.editorWrapper.classList.remove('hidden');

    const lines = tab.content.split('\n').length;
    const nums = [];
    for (let i = 1; i <= lines; i++) nums.push(i);
    els.editorGutter.textContent = nums.join('\n');
    els.editorHighlightCode.innerHTML = highlightCode(tab.content, tab.language);

    els.statusFile.textContent = tab.path;
    els.statusLang.textContent = tab.language || 'Text';
    els.statusSaved.textContent = tab.content === tab.savedContent ? 'Saved' : 'Modified •';
    updateCursorPosition();
    renderTabs();
    renderFileTree();
  }

  function updateCursorPosition() {
    const ta = els.editorTextarea;
    const pos = ta.selectionStart || 0;
    const before = ta.value.slice(0, pos);
    const lines = before.split('\n');
    els.statusCursor.textContent = `Ln ${lines.length}, Col ${lines[lines.length - 1].length + 1}`;
  }

  function selectTab(path) {
    const tab = state.openTabs.find(t => t.path === path);
    if (!tab) return;
    state.activePath = path;
    els.editorTextarea.value = tab.content;
    updateEditorVisuals();
  }

  function closeTab(path, force) {
    const idx = state.openTabs.findIndex(t => t.path === path);
    if (idx < 0) return;
    state.openTabs.splice(idx, 1);
    if (state.activePath === path) {
      const next = state.openTabs[idx] || state.openTabs[idx - 1] || null;
      state.activePath = next ? next.path : null;
      if (next) {
        els.editorTextarea.value = next.content;
      }
    }
    updateEditorVisuals();
  }

  async function openFile(path, langHint, lineNumber) {
    const existing = state.openTabs.find(t => t.path === path);
    if (existing) {
      selectTab(path);
      return;
    }
    try {
      const data = await apiFetch('/api/file?path=' + encodeURIComponent(path));
      const meta = state.files.find(f => f.relativePath === path);
      const tab = {
        path: path,
        name: path.split('/').pop(),
        language: langHint || (meta && meta.language) || guessLang(path),
        content: data.content || '',
        savedContent: data.content || '',
      };
      state.openTabs.push(tab);
      selectTab(path);
      if (lineNumber && lineNumber > 1) {
        const lines = tab.content.split('\n').slice(0, lineNumber - 1);
        const offset = lines.join('\n').length + 1;
        els.editorTextarea.focus();
        els.editorTextarea.setSelectionRange(offset, offset);
      }
    } catch (err) {
      logOutput('Failed to open ' + path + ': ' + err.message);
    }
  }

  function guessLang(path) {
    const ext = (path.split('.').pop() || '').toLowerCase();
    const map = { kt: 'Kotlin', kts: 'Kotlin', js: 'JavaScript', ts: 'TypeScript', html: 'HTML', css: 'CSS', json: 'JSON', py: 'Python', md: 'Markdown', sh: 'Shell' };
    return map[ext] || 'Text';
  }

  async function saveActiveFile() {
    const tab = state.openTabs.find(t => t.path === state.activePath);
    if (!tab) return;
    els.statusSaved.textContent = 'Saving...';
    try {
      await apiFetch('/api/file', {
        method: 'POST',
        body: JSON.stringify({ path: tab.path, content: tab.content }),
      });
      tab.savedContent = tab.content;
      updateEditorVisuals();
      logOutput('Saved ' + tab.path);
      if (window.VsUltraBridge && window.VsUltraBridge.postStatusNotice) {
        window.VsUltraBridge.postStatusNotice('Saved ' + tab.path);
      }
      if (!els.panePreview.classList.contains('hidden')) {
        reloadPreviewIframe();
      }
    } catch (err) {
      els.statusSaved.textContent = 'Save Error';
      logOutput('Save failed: ' + err.message);
    }
  }

  async function refreshFiles() {
    const data = await apiFetch('/api/files');
    state.files = data.files || [];
    renderFileTree();
  }

  async function runSearch() {
    const q = els.searchInput.value.trim();
    els.searchResults.innerHTML = '';
    if (!q) return;
    try {
      const data = await apiFetch('/api/search?q=' + encodeURIComponent(q));
      const matches = data.matches || [];
      if (!matches.length) {
        els.searchResults.innerHTML = '<div style="padding:10px;color:#8b949e">No matches found</div>';
        return;
      }
      matches.forEach(function (hit) {
        const div = document.createElement('div');
        div.className = 'wb-search-hit';
        const p = document.createElement('div');
        p.className = 'wb-search-path';
        p.textContent = hit.relativePath + (hit.lineNumber > 0 ? ':' + hit.lineNumber : '');
        const sn = document.createElement('div');
        sn.className = 'wb-search-snippet';
        sn.textContent = hit.snippet || '';
        div.appendChild(p);
        div.appendChild(sn);
        div.onclick = function () { openFile(hit.relativePath, null, hit.lineNumber); };
        els.searchResults.appendChild(div);
      });
    } catch (err) {
      logOutput('Search error: ' + err.message);
    }
  }

  async function runTerminal(cmdRaw) {
    const cmd = (cmdRaw || els.terminalInput.value).trim();
    if (!cmd) return;
    els.terminalInput.value = '';
    state.cmdHistory.unshift(cmd);
    state.cmdHistoryIdx = -1;
    els.terminalOutput.textContent += `$ ${cmd}\n`;
    els.terminalOutput.scrollTop = els.terminalOutput.scrollHeight;
    try {
      const res = await apiFetch('/api/terminal', {
        method: 'POST',
        body: JSON.stringify({ command: cmd }),
      });
      if (res.stdout) els.terminalOutput.textContent += res.stdout + (res.stdout.endsWith('\n') ? '' : '\n');
      if (res.stderr) els.terminalOutput.textContent += '[stderr] ' + res.stderr + (res.stderr.endsWith('\n') ? '' : '\n');
      if (!res.stdout && !res.stderr) els.terminalOutput.textContent += `(exit ${res.exitCode})\n`;
      els.terminalOutput.scrollTop = els.terminalOutput.scrollHeight;
      await refreshFiles();
    } catch (err) {
      els.terminalOutput.textContent += `[error] ${err.message}\n`;
    }
  }

  function showPanelTab(which) {
    els.bottomPanel.classList.remove('hidden');
    [els.tabTerminal, els.tabPreview, els.tabOutput].forEach(t => t.classList.remove('active'));
    [els.paneTerminal, els.panePreview, els.paneOutput].forEach(p => p.classList.add('hidden'));
    if (which === 'terminal') {
      els.tabTerminal.classList.add('active');
      els.paneTerminal.classList.remove('hidden');
    } else if (which === 'preview') {
      els.tabPreview.classList.add('active');
      els.panePreview.classList.remove('hidden');
      reloadPreviewIframe();
    } else {
      els.tabOutput.classList.add('active');
      els.paneOutput.classList.remove('hidden');
    }
  }

  function reloadPreviewIframe() {
    const previewUrl = (state.workspaceInfo && state.workspaceInfo.previewUrl) || '';
    if (!previewUrl) {
      els.previewUrlLabel.textContent = 'Dev Server not started yet';
      return;
    }
    els.previewUrlLabel.textContent = previewUrl;
    els.previewIframe.src = previewUrl + (previewUrl.includes('?') ? '&' : '?') + '_t=' + Date.now();
  }

  function openModal(title, defaultValue, onConfirm) {
    els.modalTitle.textContent = title;
    els.modalInput.value = defaultValue || '';
    state.modalAction = onConfirm;
    els.modal.classList.remove('hidden');
    setTimeout(function () { els.modalInput.focus(); els.modalInput.select(); }, 30);
  }

  function closeModal() {
    els.modal.classList.add('hidden');
    state.modalAction = null;
  }

  function updateFindMatches(moveNext) {
    const needle = els.findInput.value;
    const tab = state.openTabs.find(t => t.path === state.activePath);
    if (!tab || !needle) {
      els.findCount.textContent = '0';
      return;
    }
    const text = tab.content;
    const matches = [];
    let idx = text.indexOf(needle);
    while (idx !== -1) {
      matches.push(idx);
      idx = text.indexOf(needle, idx + needle.length);
    }
    els.findCount.textContent = `${matches.length} hit(s)`;
    if (moveNext && matches.length) {
      state.findCursor = (state.findCursor + 1) % matches.length;
      const start = matches[state.findCursor];
      els.editorTextarea.focus();
      els.editorTextarea.setSelectionRange(start, start + needle.length);
    }
  }

  // Event Wiring
  els.btnToggleSidebar.onclick = function () { els.sidebar.classList.toggle('hidden'); };
  els.actExplorer.onclick = function () {
    els.sidebar.classList.remove('hidden');
    els.actExplorer.classList.add('active');
    els.actSearch.classList.remove('active');
    els.viewExplorer.classList.remove('hidden');
    els.viewSearch.classList.add('hidden');
  };
  els.actSearch.onclick = function () {
    els.sidebar.classList.remove('hidden');
    els.actSearch.classList.add('active');
    els.actExplorer.classList.remove('active');
    els.viewSearch.classList.remove('hidden');
    els.viewExplorer.classList.add('hidden');
    els.searchInput.focus();
  };

  document.getElementById('btn-save').onclick = saveActiveFile;
  document.getElementById('btn-find').onclick = function () {
    els.findBar.classList.toggle('hidden');
    if (!els.findBar.classList.contains('hidden')) els.findInput.focus();
  };
  document.getElementById('btn-terminal').onclick = function () {
    if (els.bottomPanel.classList.contains('hidden')) showPanelTab('terminal');
    else els.bottomPanel.classList.toggle('hidden');
  };
  document.getElementById('btn-preview').onclick = function () { showPanelTab('preview'); };
  document.getElementById('btn-host-menu').onclick = function () {
    if (window.VsUltraBridge && window.VsUltraBridge.openFloatingControlMenu) {
      window.VsUltraBridge.openFloatingControlMenu();
    }
  };

  document.getElementById('btn-new-file').onclick = function () {
    openModal('Create New File (e.g. src/app.js)', 'app.js', async function (name) {
      if (!name) return;
      await apiFetch('/api/file', { method: 'POST', body: JSON.stringify({ path: name, content: '' }) });
      await refreshFiles();
      await openFile(name);
    });
  };
  document.getElementById('btn-new-folder').onclick = function () {
    openModal('Create Folder (e.g. src/components)', 'src', async function (dir) {
      if (!dir) return;
      await apiFetch('/api/mkdir', { method: 'POST', body: JSON.stringify({ path: dir }) });
      await refreshFiles();
    });
  };
  document.getElementById('btn-refresh-files').onclick = refreshFiles;
  document.getElementById('btn-empty-new-file').onclick = function () { document.getElementById('btn-new-file').click(); };
  document.getElementById('btn-empty-terminal').onclick = function () { showPanelTab('terminal'); };
  document.getElementById('btn-empty-preview').onclick = function () { showPanelTab('preview'); };

  els.btnRunSearch.onclick = runSearch;
  els.searchInput.onkeydown = function (e) { if (e.key === 'Enter') runSearch(); };

  els.editorTextarea.addEventListener('input', function () {
    const tab = state.openTabs.find(t => t.path === state.activePath);
    if (!tab) return;
    tab.content = els.editorTextarea.value;
    updateEditorVisuals();
  });
  els.editorTextarea.addEventListener('scroll', function () {
    els.editorHighlight.scrollTop = els.editorTextarea.scrollTop;
    els.editorHighlight.scrollLeft = els.editorTextarea.scrollLeft;
    els.editorGutter.scrollTop = els.editorTextarea.scrollTop;
  });
  els.editorTextarea.addEventListener('keyup', updateCursorPosition);
  els.editorTextarea.addEventListener('click', updateCursorPosition);
  els.editorTextarea.addEventListener('keydown', function (e) {
    if (e.key === 'Tab') {
      e.preventDefault();
      const s = this.selectionStart;
      const end = this.selectionEnd;
      this.value = this.value.substring(0, s) + '  ' + this.value.substring(end);
      this.selectionStart = this.selectionEnd = s + 2;
      this.dispatchEvent(new Event('input'));
    }
  });

  window.addEventListener('keydown', function (e) {
    if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 's') {
      e.preventDefault();
      saveActiveFile();
    } else if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'f') {
      e.preventDefault();
      els.findBar.classList.remove('hidden');
      els.findInput.focus();
    } else if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'b') {
      e.preventDefault();
      els.sidebar.classList.toggle('hidden');
    }
  });

  els.findInput.addEventListener('input', function () { state.findCursor = -1; updateFindMatches(false); });
  document.getElementById('btn-find-next').onclick = function () { updateFindMatches(true); };
  document.getElementById('btn-find-close').onclick = function () { els.findBar.classList.add('hidden'); };
  document.getElementById('btn-replace-one').onclick = function () {
    const tab = state.openTabs.find(t => t.path === state.activePath);
    const needle = els.findInput.value;
    if (!tab || !needle) return;
    tab.content = tab.content.replace(needle, els.replaceInput.value);
    els.editorTextarea.value = tab.content;
    updateEditorVisuals();
  };
  document.getElementById('btn-replace-all').onclick = function () {
    const tab = state.openTabs.find(t => t.path === state.activePath);
    const needle = els.findInput.value;
    if (!tab || !needle) return;
    tab.content = tab.content.split(needle).join(els.replaceInput.value);
    els.editorTextarea.value = tab.content;
    updateEditorVisuals();
  };

  els.tabTerminal.onclick = function () { showPanelTab('terminal'); };
  els.tabPreview.onclick = function () { showPanelTab('preview'); };
  els.tabOutput.onclick = function () { showPanelTab('output'); };
  document.getElementById('btn-panel-close').onclick = function () { els.bottomPanel.classList.add('hidden'); };
  document.getElementById('btn-panel-clear').onclick = function () {
    if (!els.paneTerminal.classList.contains('hidden')) els.terminalOutput.textContent = '';
    else els.outputLog.textContent = '';
  };

  document.getElementById('btn-term-run').onclick = function () { runTerminal(); };
  els.terminalInput.addEventListener('keydown', function (e) {
    if (e.key === 'Enter') runTerminal();
    else if (e.key === 'ArrowUp' && state.cmdHistory.length) {
      e.preventDefault();
      state.cmdHistoryIdx = Math.min(state.cmdHistoryIdx + 1, state.cmdHistory.length - 1);
      els.terminalInput.value = state.cmdHistory[state.cmdHistoryIdx];
    } else if (e.key === 'ArrowDown') {
      e.preventDefault();
      state.cmdHistoryIdx = Math.max(state.cmdHistoryIdx - 1, -1);
      els.terminalInput.value = state.cmdHistoryIdx >= 0 ? state.cmdHistory[state.cmdHistoryIdx] : '';
    }
  });
  document.querySelectorAll('.wb-chip').forEach(function (chip) {
    chip.onclick = function () { runTerminal(chip.getAttribute('data-cmd')); };
  });

  document.getElementById('btn-preview-reload').onclick = reloadPreviewIframe;
  document.getElementById('btn-preview-open-tab').onclick = function () {
    const previewUrl = (state.workspaceInfo && state.workspaceInfo.previewUrl) || '';
    if (previewUrl) window.location.href = previewUrl;
  };

  els.modalCancel.onclick = closeModal;
  els.modalConfirm.onclick = async function () {
    const val = els.modalInput.value.trim();
    const fn = state.modalAction;
    closeModal();
    if (fn && val) {
      try { await fn(val); } catch (e) { logOutput('Action failed: ' + e.message); }
    }
  };
  els.modalInput.addEventListener('keydown', function (e) {
    if (e.key === 'Enter') els.modalConfirm.click();
    if (e.key === 'Escape') closeModal();
  });

  async function bootstrap() {
    try {
      const info = await apiFetch('/api/workspace-info');
      state.workspaceInfo = info;
      els.wsBadge.textContent = info.workspaceSlug || 'workspace';
      els.statusApi.textContent = `API :${info.apiPort || '?'}`;
      els.terminalOutput.textContent = `VS Ultra Integrated Terminal — ${info.workspaceDir || ''}\nType a command or tap a chip above.\n`;
      await refreshFiles();
      const preferred = state.files.find(f => !f.isDirectory && f.relativePath === 'index.html')
        || state.files.find(f => !f.isDirectory && f.relativePath === 'README.md')
        || state.files.find(f => !f.isDirectory);
      if (preferred) {
        await openFile(preferred.relativePath, preferred.language);
      }
      logOutput(`Workbench bootstrapped (${info.workspaceId}, API :${info.apiPort}, Dev :${info.devPort})`);
    } catch (err) {
      els.statusApi.textContent = 'API: Offline';
      logOutput('Bootstrap failed: ' + err.message);
    }
  }

  bootstrap();
})();
