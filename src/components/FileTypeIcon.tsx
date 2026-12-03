import { Braces, FileText, Hash } from 'lucide-react';

export function FileTypeIcon({ name }: { name: string }) {
  if (/\.tsx?$/i.test(name)) {
    return <span aria-hidden className="inline-grid h-[13px] w-[15px] shrink-0 place-items-center rounded-[2px] bg-[#56a8f5]/15 text-[8px] font-bold leading-none text-[#56a8f5]">TS</span>;
  }
  if (/\.json$/i.test(name)) {
    return <Braces aria-hidden size={14} className="shrink-0 text-warning" />;
  }
  if (/\.css$/i.test(name)) return <Hash aria-hidden size={14} className="shrink-0 text-[#c77dbb]" />;
  return <FileText aria-hidden className="size-3.5 shrink-0 text-muted" />;
}
