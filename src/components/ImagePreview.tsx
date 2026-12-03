import { useEffect, useState } from 'react';
import { ImageOff } from 'lucide-react';
import { readProjectImage } from '../lib/tauri-bridge';

const imageTypes: Readonly<Record<string, string | undefined>> = {
  png: 'image/png',
  jpg: 'image/jpeg',
  jpeg: 'image/jpeg',
  svg: 'image/svg+xml',
  webp: 'image/webp',
};

export function projectImageType(path: string) {
  return imageTypes[path.match(/\.([A-Za-z]+)$/)?.[1].toLowerCase() ?? ''];
}

function fileSize(bytes: number) {
  if (bytes < 1024) return bytes + ' B';
  if (bytes < 1024 * 1024) return (bytes / 1024).toFixed(1) + ' KB';
  return (bytes / (1024 * 1024)).toFixed(1) + ' MB';
}

export function ImagePreview({ root, path, name, type }: { root: string | null; path: string; name: string; type: string }) {
  const [image, setImage] = useState<{ url: string; size: number } | null>(null);
  const [dimensions, setDimensions] = useState<{ width: number; height: number } | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    if (!root) return;
    let disposed = false;
    let url: string | undefined;
    void readProjectImage(root, path).then((bytes) => {
      if (disposed) return;
      const blob = new Blob([bytes], { type });
      url = URL.createObjectURL(blob);
      setImage({ url, size: blob.size });
    }).catch((reason) => {
      if (!disposed) setError(String(reason));
    });
    return () => {
      disposed = true;
      if (url) URL.revokeObjectURL(url);
    };
  }, [path, root, type]);

  return (
    <div className="image-preview">
      <div className="image-preview-stage">
        {error || !root ? (
          <div className="preview-message" role="status">
            <ImageOff size={22} aria-hidden />
            <span>{error ?? 'Open a local project to preview its images.'}</span>
          </div>
        ) : image ? (
          <img src={image.url} alt={name} draggable={false}
            onLoad={(event) => setDimensions({ width: event.currentTarget.naturalWidth, height: event.currentTarget.naturalHeight })}
            onError={() => setError('This image could not be decoded.')} />
        ) : <span className="preview-message" role="status">Loading image…</span>}
      </div>
      <div className="image-preview-details">
        <strong>{name}</strong>
        {dimensions && <span>{dimensions.width} × {dimensions.height} px</span>}
        {image && <span title={image.size + ' bytes'}>{fileSize(image.size)}</span>}
      </div>
    </div>
  );
}
