(() => {
    const API_BASE = '/api/urls';
    const PAGE_SIZE = 8;
    let currentPage = 0;

    // Elements
    const themeToggle = document.getElementById('themeToggle');
    const themeIcon = document.getElementById('themeIcon');
    const themeLabel = document.getElementById('themeLabel');

    const form = document.getElementById('shortenForm');
    const originalUrlInput = document.getElementById('originalUrl');
    const customAliasInput = document.getElementById('customAlias');
    const expiryModeSelect = document.getElementById('expiryMode');
    const expiryDaysGroup = document.getElementById('expiryDaysGroup');
    const expiryDatetimeGroup = document.getElementById('expiryDatetimeGroup');
    const expiryDaysInput = document.getElementById('expiryDays');
    const expiresAtInput = document.getElementById('expiresAt');

    const urlError = document.getElementById('urlError');
    const aliasError = document.getElementById('aliasError');
    const expiryDaysError = document.getElementById('expiryDaysError');
    const expiresAtError = document.getElementById('expiresAtError');

    const submitBtn = document.getElementById('submitBtn');
    const submitSpinner = document.getElementById('submitSpinner');
    const submitText = document.getElementById('submitText');

    const alertBox = document.getElementById('alertBox');
    const resultCard = document.getElementById('resultCard');
    const shortUrlLink = document.getElementById('shortUrlLink');
    const reusedBadge = document.getElementById('reusedBadge');
    const copyBtn = document.getElementById('copyBtn');

    const refreshBtn = document.getElementById('refreshBtn');
    const tableLoading = document.getElementById('tableLoading');
    const emptyState = document.getElementById('emptyState');
    const tableWrapper = document.getElementById('tableWrapper');
    const linksTableBody = document.getElementById('linksTableBody');
    const prevPageBtn = document.getElementById('prevPageBtn');
    const nextPageBtn = document.getElementById('nextPageBtn');
    const pageInfo = document.getElementById('pageInfo');

    const statsModal = document.getElementById('statsModal');
    const modalBody = document.getElementById('modalBody');
    const closeModalBtn = document.getElementById('closeModalBtn');

    // Theme management
    function initTheme() {
        const saved = localStorage.getItem('theme');
        const prefersDark = window.matchMedia && window.matchMedia('(prefers-color-scheme: dark)').matches;
        const theme = saved || (prefersDark ? 'dark' : 'light');
        applyTheme(theme);
    }

    function applyTheme(theme) {
        document.documentElement.setAttribute('data-theme', theme);
        localStorage.setItem('theme', theme);
        themeIcon.innerHTML = theme === 'dark' ? '&#9728;' : '&#9790;';
        themeLabel.textContent = theme === 'dark' ? 'Light' : 'Dark';
    }

    themeToggle.addEventListener('click', () => {
        const current = document.documentElement.getAttribute('data-theme');
        applyTheme(current === 'dark' ? 'light' : 'dark');
    });

    // Expiry mode toggle
    expiryModeSelect.addEventListener('change', () => {
        const mode = expiryModeSelect.value;
        expiryDaysGroup.classList.toggle('hidden', mode !== 'days');
        expiryDatetimeGroup.classList.toggle('hidden', mode !== 'datetime');
        expiryDaysError.textContent = '';
        expiresAtError.textContent = '';
    });

    function clearErrors() {
        urlError.textContent = '';
        aliasError.textContent = '';
        expiryDaysError.textContent = '';
        expiresAtError.textContent = '';
        alertBox.classList.add('hidden');
    }

    function showAlert(message, type) {
        alertBox.textContent = message;
        alertBox.className = `alert alert-${type}`;
    }

    function setSubmitting(loading) {
        submitBtn.disabled = loading;
        submitSpinner.classList.toggle('hidden', !loading);
        submitText.textContent = loading ? 'Shortening...' : 'Shorten URL';
    }

    function validateInputs() {
        clearErrors();
        let valid = true;

        const urlVal = originalUrlInput.value.trim();
        if (!urlVal) {
            urlError.textContent = 'Please enter a URL.';
            valid = false;
        } else if (urlVal.length > 2048) {
            urlError.textContent = 'URL must not exceed 2048 characters.';
            valid = false;
        } else {
            try {
                const parsed = new URL(urlVal);
                if (parsed.protocol !== 'http:' && parsed.protocol !== 'https:') {
                    urlError.textContent = 'Only http:// and https:// URLs are allowed.';
                    valid = false;
                } else if (parsed.origin === window.location.origin) {
                    urlError.textContent = 'Cannot shorten a URL from this service. Enter the original destination URL instead.';
                    valid = false;
                }
            } catch {
                urlError.textContent = 'Please enter a valid URL (e.g. https://example.com).';
                valid = false;
            }
        }

        const aliasVal = customAliasInput.value.trim();
        if (aliasVal) {
            if (!/^[a-zA-Z0-9-]{4,20}$/.test(aliasVal) || aliasVal.startsWith('-') || aliasVal.endsWith('-')) {
                aliasError.textContent = 'Must be 4-20 alphanumeric/hyphen chars (no leading/trailing hyphen).';
                valid = false;
            }
        }

        const mode = expiryModeSelect.value;
        if (mode === 'days') {
            const days = Number(expiryDaysInput.value);
            if (!Number.isInteger(days) || days < 1 || days > 3650) {
                expiryDaysError.textContent = 'Enter a whole number between 1 and 3650.';
                valid = false;
            }
        } else if (mode === 'datetime') {
            if (!expiresAtInput.value) {
                expiresAtError.textContent = 'Select a future date and time.';
                valid = false;
            } else if (new Date(expiresAtInput.value) <= new Date()) {
                expiresAtError.textContent = 'Expiration must be in the future.';
                valid = false;
            }
        }

        return valid;
    }

    form.addEventListener('submit', async (e) => {
        e.preventDefault();
        if (!validateInputs()) {
            return;
        }

        const payload = {
            originalUrl: originalUrlInput.value.trim()
        };

        const alias = customAliasInput.value.trim();
        if (alias) {
            payload.customAlias = alias;
        }

        const mode = expiryModeSelect.value;
        if (mode === 'days') {
            payload.expiryDays = Number(expiryDaysInput.value);
        } else if (mode === 'datetime') {
            payload.expiresAt = expiresAtInput.value.length === 16
                ? `${expiresAtInput.value}:00`
                : expiresAtInput.value;
        }

        setSubmitting(true);
        resultCard.classList.add('hidden');

        try {
            const res = await fetch(API_BASE, {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify(payload)
            });
            const data = await res.json();

            if (!res.ok) {
                showAlert(data.message || 'Failed to shorten URL.', 'error');
                return;
            }

            shortUrlLink.href = data.shortUrl;
            shortUrlLink.textContent = data.shortUrl;
            reusedBadge.classList.toggle('hidden', !data.reused);
            resultCard.classList.remove('hidden');
            showAlert(
                data.reused ? 'Existing active short link returned.' : 'Short link created successfully!',
                'success'
            );

            form.reset();
            expiryDaysGroup.classList.add('hidden');
            expiryDatetimeGroup.classList.add('hidden');
            currentPage = 0;
            await loadRecentLinks();
        } catch {
            showAlert('Network error while contacting the server.', 'error');
        } finally {
            setSubmitting(false);
        }
    });

    copyBtn.addEventListener('click', async () => {
        const text = shortUrlLink.textContent;
        if (!text) return;
        try {
            await navigator.clipboard.writeText(text);
            copyBtn.textContent = 'Copied!';
            setTimeout(() => { copyBtn.textContent = 'Copy'; }, 1800);
        } catch {
            showAlert('Could not copy to clipboard.', 'error');
        }
    });

    async function loadRecentLinks() {
        tableLoading.classList.remove('hidden');
        tableWrapper.classList.add('hidden');
        emptyState.classList.add('hidden');

        try {
            const res = await fetch(`${API_BASE}?page=${currentPage}&size=${PAGE_SIZE}`);
            if (!res.ok) {
                throw new Error('Failed to load links');
            }
            const data = await res.json();
            renderTable(data);
        } catch {
            showAlert('Unable to load recent links.', 'error');
        } finally {
            tableLoading.classList.add('hidden');
        }
    }

    function renderTable(data) {
        linksTableBody.innerHTML = '';
        const items = data.content || [];

        if (items.length === 0) {
            emptyState.classList.remove('hidden');
            tableWrapper.classList.add('hidden');
        } else {
            emptyState.classList.add('hidden');
            tableWrapper.classList.remove('hidden');

            items.forEach((item) => {
                const tr = document.createElement('tr');

                const shortTd = document.createElement('td');
                const shortA = document.createElement('a');
                shortA.href = item.shortUrl;
                shortA.target = '_blank';
                shortA.rel = 'noopener noreferrer';
                shortA.textContent = item.shortCode;
                shortA.className = 'short-url-link';
                shortTd.appendChild(shortA);

                const origTd = document.createElement('td');
                origTd.className = 'url-cell';
                origTd.title = item.originalUrl;
                origTd.textContent = item.originalUrl;

                const clicksTd = document.createElement('td');
                clicksTd.textContent = String(item.clickCount ?? 0);

                const createdTd = document.createElement('td');
                createdTd.textContent = formatDate(item.createdAt);

                const expiresTd = document.createElement('td');
                if (item.expiresAt) {
                    const isExpired = new Date(item.expiresAt) < new Date();
                    expiresTd.textContent = formatDate(item.expiresAt);
                    if (isExpired) {
                        const badge = document.createElement('span');
                        badge.className = 'badge badge-expired';
                        badge.textContent = ' Expired';
                        expiresTd.appendChild(document.createTextNode(' '));
                        expiresTd.appendChild(badge);
                    }
                } else {
                    expiresTd.textContent = 'Never';
                }

                const actionsTd = document.createElement('td');
                actionsTd.className = 'actions-cell';

                const statsBtn = document.createElement('button');
                statsBtn.type = 'button';
                statsBtn.className = 'btn btn-secondary btn-sm';
                statsBtn.textContent = 'Stats';
                statsBtn.addEventListener('click', () => openStatsModal(item.shortCode));

                const deleteBtn = document.createElement('button');
                deleteBtn.type = 'button';
                deleteBtn.className = 'btn btn-danger btn-sm';
                deleteBtn.textContent = 'Delete';
                deleteBtn.addEventListener('click', () => deleteLink(item.shortCode));

                actionsTd.append(statsBtn, deleteBtn);
                tr.append(shortTd, origTd, clicksTd, createdTd, expiresTd, actionsTd);
                linksTableBody.appendChild(tr);
            });
        }

        const totalPages = Math.max(1, data.totalPages || 1);
        pageInfo.textContent = `Page ${(data.page ?? 0) + 1} of ${totalPages}`;
        prevPageBtn.disabled = (data.page ?? 0) <= 0;
        nextPageBtn.disabled = Boolean(data.last) || items.length === 0;
    }

    async function openStatsModal(shortCode) {
        statsModal.classList.remove('hidden');
        modalBody.innerHTML = '<p class="loading-state">Loading statistics...</p>';

        try {
            const res = await fetch(`${API_BASE}/${encodeURIComponent(shortCode)}/stats`);
            const data = await res.json();
            if (!res.ok) {
                modalBody.innerHTML = `<p class="field-error">${escapeHtml(data.message || 'Failed to load stats')}</p>`;
                return;
            }

            modalBody.innerHTML = `
                <div class="stats-grid">
                    <div class="stat-row">
                        <span class="stat-label">Short URL</span>
                        <span class="stat-value"><a href="${escapeHtml(data.shortUrl)}" target="_blank" rel="noopener noreferrer" class="short-url-link">${escapeHtml(data.shortUrl)}</a></span>
                    </div>
                    <div class="stat-row">
                        <span class="stat-label">Original URL</span>
                        <span class="stat-value">${escapeHtml(data.originalUrl)}</span>
                    </div>
                    <div class="stat-row">
                        <span class="stat-label">Total Clicks</span>
                        <span class="stat-value">${data.clickCount}</span>
                    </div>
                    <div class="stat-row">
                        <span class="stat-label">Created At</span>
                        <span class="stat-value">${escapeHtml(formatDate(data.createdAt))}</span>
                    </div>
                    <div class="stat-row">
                        <span class="stat-label">Last Accessed</span>
                        <span class="stat-value">${data.lastAccessedAt ? escapeHtml(formatDate(data.lastAccessedAt)) : 'Never'}</span>
                    </div>
                    <div class="stat-row">
                        <span class="stat-label">Expires At</span>
                        <span class="stat-value">${data.expiresAt ? escapeHtml(formatDate(data.expiresAt)) : 'Never'}</span>
                    </div>
                    <div class="stat-row">
                        <span class="stat-label">Status</span>
                        <span class="stat-value">${data.expired ? 'Expired' : 'Active'}</span>
                    </div>
                </div>
            `;
        } catch {
            modalBody.innerHTML = '<p class="field-error">Network error loading statistics.</p>';
        }
    }

    async function deleteLink(shortCode) {
        if (!confirm(`Delete short link "${shortCode}"?`)) {
            return;
        }
        try {
            const res = await fetch(`${API_BASE}/${encodeURIComponent(shortCode)}`, { method: 'DELETE' });
            if (!res.ok) {
                const err = await res.json().catch(() => ({}));
                showAlert(err.message || 'Failed to delete link.', 'error');
                return;
            }
            showAlert(`Deleted link "${shortCode}".`, 'success');
            await loadRecentLinks();
        } catch {
            showAlert('Network error while deleting link.', 'error');
        }
    }

    closeModalBtn.addEventListener('click', () => statsModal.classList.add('hidden'));
    statsModal.addEventListener('click', (e) => {
        if (e.target === statsModal) {
            statsModal.classList.add('hidden');
        }
    });

    prevPageBtn.addEventListener('click', () => {
        if (currentPage > 0) {
            currentPage -= 1;
            loadRecentLinks();
        }
    });

    nextPageBtn.addEventListener('click', () => {
        currentPage += 1;
        loadRecentLinks();
    });

    refreshBtn.addEventListener('click', loadRecentLinks);

    function formatDate(isoString) {
        if (!isoString) return '-';
        const d = new Date(isoString);
        if (Number.isNaN(d.getTime())) return isoString;
        return d.toLocaleString();
    }

    function escapeHtml(str) {
        return String(str)
            .replace(/&/g, '&amp;')
            .replace(/</g, '&lt;')
            .replace(/>/g, '&gt;')
            .replace(/"/g, '&quot;')
            .replace(/'/g, '&#39;');
    }

    initTheme();
    loadRecentLinks();
})();
