import type { ReactNode } from 'react';

interface MugLook {
  body: string;
  shade: string;
  rim: string;
  size: [number, number, number, number];
  handle?: string;
}

function Mug({ look, children }: { look: MugLook; children?: ReactNode }) {
  const { body, shade, rim, size, handle = shade } = look;
  const [x, y, w, h] = size;
  const right = x + w;
  return (
    <>
      <path
        d={`M${right - 6} ${y + h * 0.2} h20 a${h * 0.28} ${h * 0.28} 0 0 1 0 ${h * 0.56} h-20`}
        fill="none"
        stroke={handle}
        strokeWidth="13"
      />
      <path d={`M${x} ${y} h${w} v${h - 22} a22 22 0 0 1 -22 22 h${44 - w} a22 22 0 0 1 -22 -22 z`} fill={body} />
      <path d={`M${right - w * 0.24} ${y} h${w * 0.24} v${h - 22} a22 22 0 0 1 -22 22 h${22 - w * 0.24} z`} fill={shade} />
      <rect x={x + 12} y={y + 20} width="9" height={h * 0.52} rx="4.5" fill="#fff" opacity=".45" />
      {children}
      <ellipse cx={x + w / 2} cy={y} rx={w / 2} ry="11" fill={rim} />
      <ellipse cx={x + w / 2} cy={y + 1} rx={w / 2 - 8} ry="7" fill="#5b3a26" />
    </>
  );
}

const steam = (
  <g fill="none" stroke="#fff" strokeWidth="6" strokeLinecap="round" opacity=".85">
    <path d="M136 62c-10-12 10-18 0-32" />
    <path d="M164 62c-10-12 10-18 0-32" />
  </g>
);

const pictures: Record<string, { sky: string; art: ReactNode }> = {
  'trail-backpack': {
    sky: '#d9e8df',
    art: (
      <>
        <path d="M132 46a28 26 0 0 1 56 0" fill="none" stroke="#174a37" strokeWidth="9" />
        <path d="M96 92a64 52 0 0 1 128 0v84a16 16 0 0 1-16 16h-96a16 16 0 0 1-16-16z" fill="#1f7a58" />
        <path d="M194 48a64 52 0 0 1 30 44v84a16 16 0 0 1-16 16h-14z" fill="#186247" />
        <path d="M96 92a64 52 0 0 1 128 0v6H96z" fill="#25906a" />
        <rect x="114" y="122" width="92" height="56" rx="12" fill="#f0a13a" />
        <path d="M114 142h92" stroke="#c77c1b" strokeWidth="5" />
        <rect x="152" y="136" width="16" height="13" rx="3" fill="#fff4dc" />
        <path d="M126 92v24M194 92v24" stroke="#123c2d" strokeWidth="8" strokeLinecap="round" />
        <rect x="80" y="126" width="18" height="52" rx="9" fill="#174a37" />
        <rect x="222" y="126" width="18" height="52" rx="9" fill="#123c2d" />
      </>
    ),
  },
  'canvas-tote': {
    sky: '#f5e6d3',
    art: (
      <>
        <path d="M128 84V60a32 32 0 0 1 64 0v24" fill="none" stroke="#a86f3d" strokeWidth="9" />
        <path d="M92 80h136l12 112H80z" fill="#f3e2c3" />
        <path d="M196 80h32l12 112h-36z" fill="#e2c99c" />
        <path d="M92 80h136l2 14H90z" fill="#d8b98a" />
        <path d="M160 168c-30-20-34-38-20-46 10-5 18 2 20 9 2-7 10-14 20-9 14 8 10 26-20 46z" fill="#c8553d" />
      </>
    ),
  },
  'stoneware-mug': {
    sky: '#e3dfd8',
    art: (
      <Mug look={{ body: '#7f97a8', shade: '#66808f', rim: '#94aabb', size: [100, 80, 104, 108] }}>
        <path d="M100 138h104v28a22 22 0 0 1-22 22h-60a22 22 0 0 1-22-22z" fill="#cdbba4" />
        <g fill="#51646f">
          <circle cx="124" cy="112" r="3" />
          <circle cx="150" cy="124" r="2.5" />
          <circle cx="170" cy="106" r="3" />
          <circle cx="140" cy="154" r="2.5" />
          <circle cx="166" cy="164" r="3" />
        </g>
      </Mug>
    ),
  },
  'enamel-mug': {
    sky: '#d6e6f2',
    art: (
      <Mug look={{ body: '#fdfdfb', shade: '#e2e7ea', rim: '#1f4f8a', size: [102, 88, 104, 98], handle: '#1f4f8a' }}>
        <g fill="#1f4f8a" opacity=".85">
          <circle cx="128" cy="124" r="4" />
          <circle cx="152" cy="140" r="4" />
          <circle cx="134" cy="160" r="4" />
          <circle cx="172" cy="118" r="4" />
          <circle cx="176" cy="156" r="4" />
        </g>
      </Mug>
    ),
  },
  'desk-lamp': {
    sky: '#2f4457',
    art: (
      <>
        <path d="M150 92l-62 100h180l-58-122z" fill="#ffe9a8" opacity=".38" />
        <path d="M108 184l22-62 46-50" fill="none" stroke="#e8edf1" strokeWidth="8" strokeLinecap="round" strokeLinejoin="round" />
        <circle cx="130" cy="122" r="8" fill="#f0a13a" />
        <path d="M150 96a38 38 0 0 1 62-28z" fill="#f0a13a" transform="translate(0 -4)" />
        <circle cx="184" cy="84" r="11" fill="#fff3c4" />
        <rect x="74" y="180" width="72" height="12" rx="6" fill="#e8edf1" />
      </>
    ),
  },
  'glass-mug': {
    sky: '#dff0ee',
    art: (
      <>
        <path d="M204 102h16a28 28 0 0 1 0 56h-16" fill="none" stroke="#9cc9c6" strokeWidth="10" />
        <path d="M102 74h104v96a20 20 0 0 1-20 20h-64a20 20 0 0 1-20-20z" fill="#ffffff" opacity=".7" />
        <path d="M114 104h80v62a12 12 0 0 1-12 12h-56a12 12 0 0 1-12-12z" fill="#b8652a" />
        <path d="M114 104h80v14h-80z" fill="#e0a266" />
        <path d="M102 74h104v96a20 20 0 0 1-20 20h-64a20 20 0 0 1-20-20z" fill="none" stroke="#86bab7" strokeWidth="4" />
        <rect x="120" y="90" width="7" height="72" rx="3.5" fill="#fff" opacity=".7" />
        {steam}
      </>
    ),
  },
  'wool-blanket': {
    sky: '#f3dcd6',
    art: (
      <>
        <rect x="70" y="142" width="180" height="42" rx="18" fill="#8d2f3a" />
        <rect x="76" y="104" width="168" height="44" rx="18" fill="#b8434f" />
        <rect x="82" y="66" width="156" height="44" rx="18" fill="#cf5f69" />
        <g stroke="#fbe9d2" strokeWidth="6" opacity=".9">
          <path d="M112 68v40M126 68v40M196 68v40" />
          <path d="M106 106v40M120 106v40M202 106v40" />
          <path d="M100 144v38M114 144v38M208 144v38" />
        </g>
        <path d="M84 184v12M100 184v12M116 184v12M132 184v12M148 184v12M164 184v12M180 184v12M196 184v12M212 184v12M228 184v12" stroke="#fbe9d2" strokeWidth="5" strokeLinecap="round" />
      </>
    ),
  },
  'espresso-mug': {
    sky: '#ead9c8',
    art: (
      <>
        <ellipse cx="156" cy="184" rx="84" ry="12" fill="#fffaf2" />
        <ellipse cx="156" cy="181" rx="56" ry="7" fill="#e4d5c0" />
        <Mug look={{ body: '#fffaf2', shade: '#e8dcc9', rim: '#ffffff', size: [118, 112, 74, 66], handle: '#c9a27c' }} />
        <g transform="translate(4 32)">{steam}</g>
      </>
    ),
  },
  notebook: {
    sky: '#dedcf1',
    art: (
      <g transform="rotate(-7 160 118)">
        <rect x="106" y="44" width="118" height="152" rx="8" fill="#e9e6da" />
        <rect x="98" y="38" width="118" height="152" rx="8" fill="#4b4a8f" />
        <path d="M98 46a8 8 0 0 1 8-8h12v152h-12a8 8 0 0 1-8-8z" fill="#37366f" />
        <rect x="136" y="68" width="62" height="40" rx="4" fill="#f4f1e6" />
        <g fill="#4b4a8f">
          <circle cx="150" cy="80" r="2.5" /><circle cx="162" cy="80" r="2.5" /><circle cx="174" cy="80" r="2.5" /><circle cx="186" cy="80" r="2.5" />
          <circle cx="150" cy="94" r="2.5" /><circle cx="162" cy="94" r="2.5" /><circle cx="174" cy="94" r="2.5" /><circle cx="186" cy="94" r="2.5" />
        </g>
        <path d="M200 38v152" stroke="#f0a13a" strokeWidth="6" />
      </g>
    ),
  },
  'camping-mug': {
    sky: '#d3e3cf',
    art: (
      <>
        <path d="M30 192l70-104 44 60 60-78 88 122z" fill="#a9c7a2" />
        <Mug look={{ body: '#b9c3c9', shade: '#96a3ab', rim: '#dbe2e6', size: [112, 92, 96, 96], handle: '#7d8b94' }}>
          <path d="M112 116h96M112 166h96" stroke="#8a979f" strokeWidth="4" />
          <path d="M142 154l17-28 17 28z" fill="#1f7a58" />
        </Mug>
      </>
    ),
  },
  'soup-mug': {
    sky: '#fbe3c3',
    art: (
      <>
        <Mug look={{ body: '#e2703a', shade: '#c4562a', rim: '#f0a07a', size: [86, 104, 128, 84] }} />
        <path d="M82 102a68 26 0 0 1 136 0z" fill="#f3a57d" />
        <circle cx="150" cy="72" r="9" fill="#c4562a" />
      </>
    ),
  },
  'fountain-pen': {
    sky: '#d8dfe9',
    art: (
      <>
        <path d="M64 176c34-14 54 12 88 0s46-6 60-4" fill="none" stroke="#23418c" strokeWidth="5" strokeLinecap="round" />
        <g transform="rotate(-38 160 110)">
          <rect x="118" y="98" width="126" height="26" rx="13" fill="#1b2a4a" />
          <rect x="182" y="98" width="62" height="26" rx="13" fill="#2b4170" />
          <rect x="176" y="96" width="9" height="30" rx="3" fill="#d9a441" />
          <path d="M196 94h40" stroke="#d9a441" strokeWidth="5" strokeLinecap="round" />
          <path d="M118 100L78 111l40 11z" fill="#d9a441" />
          <path d="M80 111h28" stroke="#7a5716" strokeWidth="2.5" />
        </g>
      </>
    ),
  },
  'travel-mug': {
    sky: '#cfe6ea',
    art: (
      <>
        <path d="M118 66h84l-10 126a8 8 0 0 1-8 6h-48a8 8 0 0 1-8-6z" fill="#17697a" />
        <path d="M178 66h24l-10 126a8 8 0 0 1-8 6h-14z" fill="#0f4f5d" />
        <path d="M122 110h76l-4 44h-68z" fill="#f2c14e" />
        <rect x="110" y="50" width="100" height="20" rx="8" fill="#23323a" />
        <rect x="124" y="36" width="72" height="18" rx="8" fill="#34474f" />
        <rect x="130" y="76" width="7" height="28" rx="3.5" fill="#fff" opacity=".4" />
      </>
    ),
  },
  'wall-clock': {
    sky: '#efe4d2',
    art: (
      <>
        <circle cx="160" cy="112" r="78" fill="#8a5a34" />
        <circle cx="160" cy="112" r="66" fill="#fffdf8" />
        <g stroke="#3b2a1b" strokeWidth="5" strokeLinecap="round">
          <path d="M160 54v10M160 160v10M102 112h10M208 112h10" />
          <path d="M160 112V74M160 112l28 16" strokeWidth="7" />
        </g>
        <path d="M160 112l-22 34" stroke="#c8553d" strokeWidth="3" strokeLinecap="round" />
        <circle cx="160" cy="112" r="6" fill="#c8553d" />
      </>
    ),
  },
  'walnut-mug': {
    sky: '#e6ded4',
    art: (
      <Mug look={{ body: '#ffffff', shade: '#e6e6e3', rim: '#ffffff', size: [102, 80, 100, 108], handle: '#7a4a2a' }}>
        <path d="M102 150h100" stroke="#7a4a2a" strokeWidth="5" />
        <path d="M150 104c-16 8-18 24-4 32 16-6 18-24 4-32z" fill="#6f9a6a" />
      </Mug>
    ),
  },
  'water-bottle': {
    sky: '#d5e4f7',
    art: (
      <>
        <rect x="140" y="26" width="40" height="22" rx="6" fill="#23323a" />
        <path d="M138 48h44c0 14 14 18 14 36v96a16 16 0 0 1-16 16h-40a16 16 0 0 1-16-16V84c0-18 14-22 14-36z" fill="#3f7fd0" />
        <path d="M172 48h10c0 14 14 18 14 36v96a16 16 0 0 1-16 16h-8z" fill="#2f65ab" />
        <rect x="124" y="112" width="72" height="34" fill="#fff" opacity=".9" />
        <path d="M160 118c-8 10-10 14-10 17a10 10 0 0 0 20 0c0-3-2-7-10-17z" fill="#3f7fd0" />
        <rect x="134" y="76" width="7" height="30" rx="3.5" fill="#fff" opacity=".5" />
      </>
    ),
  },
};

export function ProductPicture({ id }: { id: string }) {
  const picture = pictures[id];
  if (!picture) return null;
  return (
    <svg className="picture" viewBox="0 0 320 220" preserveAspectRatio="xMidYMid slice" aria-hidden="true" focusable="false">
      <rect width="320" height="220" fill={picture.sky} />
      <ellipse cx="160" cy="194" rx="104" ry="11" fill="#1b2a22" opacity=".14" />
      <g transform="translate(22 25) scale(.86)">{picture.art}</g>
    </svg>
  );
}
