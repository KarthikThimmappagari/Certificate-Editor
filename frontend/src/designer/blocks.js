// Block types the designer offers. The backend DesignCompiler turns each into HTML; the props
// here are exactly what it reads. Keep both sides in step when adding a block type.
import {
  Heading, Type, Rows3, AlignLeft, Grid3x3, MessageSquareText, PenLine, Image, Barcode, QrCode,
  MoveVertical, Minus, PanelBottom, Code, Columns2, SeparatorHorizontal,
} from 'lucide-react';

export const BLOCK_TYPES = {
  header: {
    label: 'Letterhead', icon: Heading, hint: 'Logo, organisation name, address lines',
    props: () => ({
      layout: 'logo-center', logoSource: 'org', logoHeightMm: 22, name: '{{org.name}}', nameSize: 24,
      nameColor: '', nameFont: '', lines: ['{{org.address}}'], lineSize: 11,
      showPhoto: false, photoField: 'photo', photoWidthMm: 24, photoHeightMm: 30,
      rule: true, ruleThickness: 2, ruleColor: '#444444',
    }),
  },
  title: {
    label: 'Title', icon: Type, hint: 'Large text, e.g. CERTIFICATE OF ACHIEVEMENT or a name',
    props: () => ({ text: 'TITLE', subtitle: '', size: 18, underline: false, color: '', letterSpacing: 0 }),
  },
  fields: {
    label: 'Field list', icon: Rows3, hint: 'Label : value pairs in 1–4 columns',
    props: () => ({
      columns: 2, labelWidthPct: 40, separator: ':', valueStyle: 'plain', labelBold: true, bordered: false,
      items: [
        { label: 'Name', value: 'recipientName' },
        { label: 'Certificate No', value: 'certificate.number' },
      ],
    }),
  },
  paragraph: {
    label: 'Paragraph', icon: AlignLeft, hint: 'Certificate text with fields filled in',
    props: () => ({
      text: 'This is to certify that {{recipientName}} ...', highlightValues: 'bold', lineHeight: 2, italic: false, justify: false,
    }),
  },
  staticTable: {
    label: 'Fixed table', icon: Grid3x3, hint: 'Typed-in rows, e.g. a legend (fields allowed)',
    props: () => ({ caption: '', headerBg: '#eeeeee', fontSize: 0, headers: ['Column 1', 'Column 2'], rows: [['', '']] }),
  },
  remarks: {
    label: 'Remarks box', icon: MessageSquareText, hint: 'A boxed note or remark',
    props: () => ({ label: 'Remarks :', value: 'remarks', minHeightMm: 14, boxed: true }),
  },
  signatures: {
    label: 'Signatures', icon: PenLine, hint: 'Signature labels, optional images',
    props: () => ({
      gapMm: 14, line: false, align: 'right',
      items: [{ label: 'Coordinator', name: '', imageData: '' }, { label: 'Director', name: '', imageData: '' }],
    }),
  },
  image: {
    label: 'Image / photo', icon: Image, hint: 'Photo field, logo or a library image',
    props: () => ({ source: 'asset', field: 'photo', asset: '', data: '', widthMm: 25, heightMm: 30, shape: 'rect', borderColor: '', borderWidth: 1 }),
  },
  barcode: {
    label: 'Barcode', icon: Barcode, hint: 'Code 128 from a field',
    props: () => ({ field: 'certificate.number', widthMm: 45, heightMm: 10, showText: true, align: 'center' }),
  },
  qr: {
    label: 'QR code', icon: QrCode, hint: 'Opens the verification page or a web address',
    props: () => ({ sizeMm: 22, align: 'center', caption: 'Scan to verify' }),
  },
  columns: {
    label: 'Columns', icon: Columns2, hint: 'Place blocks side by side',
    props: () => ({ gapMm: 4, columns: [{ widthPct: 50, blocks: [] }, { widthPct: 50, blocks: [] }] }),
  },
  // Starts a new sheet for the rest of this page's blocks (top level only; ignored inside columns).
  pagebreak: { label: 'Page break', icon: SeparatorHorizontal, hint: 'Continue on a new page from here', props: () => ({}) },
  spacer: { label: 'Spacer', icon: MoveVertical, hint: 'Vertical space', props: () => ({ heightMm: 6 }) },
  divider: { label: 'Line', icon: Minus, hint: 'Horizontal rule', props: () => ({ thickness: 1, color: '#444444', lineStyle: 'solid' }) },
  footer: { label: 'Footer text', icon: PanelBottom, hint: 'Small print at the bottom', props: () => ({ text: 'Certificate No. {{certificate.number}}' }) },
  html: {
    label: 'Custom HTML', icon: Code, hint: 'Raw HTML with {{fields}} (advanced)',
    props: () => ({ html: '<div>{{recipientName}}</div>' }),
  },
};

let seq = 0;
export const newId = () => `b${Date.now().toString(36)}${(seq++).toString(36)}`;

export function newBlock(type) {
  return { id: newId(), type, hidden: false, showIf: '', style: {}, props: BLOCK_TYPES[type].props() };
}

export function blankDesign(reportType) {
  return {
    version: 1,
    page: { size: reportType?.defaultPageSize || 'A4', orientation: reportType?.defaultOrientation || 'PORTRAIT', margin: [10, 10, 10, 10] },
    theme: {
      fontFamily: 'Arial, Helvetica, sans-serif', fontSize: 12, textColor: '#222222', primaryColor: '#1f3a93', lineHeight: 1.4,
      border: { style: 'none', width: 2, color: '#333333', padding: 6, radius: 0, fullHeight: false },
      watermark: { type: 'none', source: 'org', text: '', opacity: 0.07, sizeMm: 110 },
      customCss: '',
    },
    pages: [{
      ...newPage('Page 1'),
      blocks: [newBlock('header'), { ...newBlock('title'), props: { ...BLOCK_TYPES.title.props(), text: (reportType?.name || 'REPORT').toUpperCase() } }],
    }],
  };
}

/**
 * A page of the design: each one prints on its own sheet, for every student, in order. `showIf`
 * prints the page only when that field has a value (e.g. a back page only where there are
 * co-scholastic grades).
 */
export function newPage(name) {
  return { id: newId(), name, showIf: '', blocks: [] };
}

/** A design saved before pages existed keeps its blocks as page 1. */
export function withPages(design) {
  if (!design || (Array.isArray(design.pages) && design.pages.length)) return design;
  const { blocks, ...rest } = design;
  return { ...rest, pages: [{ ...newPage('Page 1'), blocks: blocks || [] }] };
}

export const PAGE_SIZES = [
  { value: 'A4', label: 'A4 (210 × 297 mm)' },
  { value: 'A5', label: 'A5 (148 × 210 mm)' },
  { value: 'LETTER', label: 'Letter (8.5 × 11 in)' },
  { value: 'LEGAL', label: 'Legal (8.5 × 14 in)' },
  { value: 'CR80', label: 'ID card CR80 (54 × 85.6 mm)' },
];

export const FONTS = [
  'Arial, Helvetica, sans-serif',
  "'Times New Roman', Times, serif",
  'Georgia, serif',
  "Verdana, Geneva, sans-serif",
  "'Trebuchet MS', sans-serif",
  "'Courier New', monospace",
];
