async function updateDownloads() {
  const response = await fetch("https://api.github.com/repos/nikan48g/Bisnor/releases/latest");
  if (!response.ok) return;

  const { assets, tag_name: tag } = await response.json();
  const version = /^v(\d+\.\d+\.\d+)$/.exec(tag)?.[1];
  if (!version || !Array.isArray(assets)) return;

  const files = {
    android: /universal\.apk$/i,
    windows: /win.*\.exe$/i,
    linux: /linux.*\.tar\.gz$/i,
  };
  const prefix = `https://github.com/nikan48g/Bisnor/releases/download/${tag}/`;
  const downloads = Object.entries(files).map(([platform, pattern]) => {
    const asset = assets.find(({ name, browser_download_url: url }) =>
      pattern.test(name) && url?.startsWith(prefix));
    return [platform, asset?.browser_download_url];
  });

  if (downloads.some(([, url]) => !url)) return;
  for (const [platform, url] of downloads) {
    document.getElementById(`${platform}-download`).href = url;
  }
  const digits = new Intl.NumberFormat("fa-IR", { useGrouping: false });
  document.getElementById("release-version").textContent =
    version.split(".").map(part => digits.format(Number(part))).join("٫");
}

updateDownloads().catch(() => {
  // Keep the bundled release links when the GitHub API is unavailable.
});
