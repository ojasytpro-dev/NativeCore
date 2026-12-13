import stableRelease from './release-fallback.json';

export const repo = 'https://github.com/ojasytpro-dev/NativeCore';
export const release = stableRelease;
export const installer = release.assets.find(asset => /-win64\.exe$/i.test(asset.name));
export const checksumFile = release.assets.find(asset => asset.name === installer.name + '.sha256');

// The CI build has its own size and digest. Never show a local checksum for that binary.
export async function publishedInstaller(signal) {
  const url = repo.replace('github.com/', 'api.github.com/repos/');
  const response = await fetch(url + '/releases/tags/' + release.tag_name, { signal });
  if (!response.ok) return null;
  const data = await response.json();
  return data.assets.find(asset => asset.name === installer.name);
}
