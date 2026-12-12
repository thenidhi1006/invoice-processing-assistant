import { useCallback, useEffect, useMemo, useRef, useState } from 'react'
import './App.css'

const API = import.meta.env.VITE_API_URL || '/api'
const originalInvoiceUrl = (name) => `${API.replace(/\/api\/?$/, '')}/uploads/${encodeURIComponent(name || '')}`
const auditReportUrl = (id) => `${API.replace(/\/$/, '')}/invoices/${encodeURIComponent(id)}/audit-report`
const statusLabel = (status) => ({ PROCESSING: 'Processing', EXTRACTION_FAILED: 'Extraction failed', EXTRACTION_INCOMPLETE: 'Extraction incomplete', READY: 'Ready for review', REVIEW: 'Needs human review', DUPLICATE: 'Potential duplicate' }[status] || 'Needs human review')
const processingSteps = [
  { key: 'UPLOADING', label: 'Uploading invoice' },
  { key: 'READING_DOCUMENT', label: 'Reading document' },
  { key: 'EXTRACTING_INFORMATION', label: 'Extracting invoice information' },
  { key: 'VERIFYING_CALCULATIONS', label: 'Verifying calculations' },
  { key: 'PREPARING_REVIEW_RESULTS', label: 'Preparing the review page and source links.' },
]
const evidenceLabels = { vendorName: 'Vendor name', vendorAddress: 'Vendor address', vendorGstin: 'Vendor GSTIN', buyerName: 'Buyer name', buyerAddress: 'Buyer address', buyerGstin: 'Buyer GSTIN', invoiceNumber: 'Invoice number', invoiceDate: 'Invoice date', dueDate: 'Due date', purchaseOrderNumber: 'Purchase order', currency: 'Currency', subtotal: 'Subtotal', discount: 'Discount', discountRate: 'Discount rate', taxableValue: 'Taxable value', taxRate: 'Tax rate', cgst: 'CGST', sgst: 'SGST', igst: 'IGST', tax: 'Total tax', shipping: 'Shipping', grandTotal: 'Grand total', paymentDetails: 'Payment details', description: 'Description', hsnSac: 'HSN/SAC', quantity: 'Quantity', unitPrice: 'Unit price', amount: 'Line amount' }
const makeId = () => globalThis.crypto?.randomUUID?.() || `${Date.now()}-${Math.random().toString(16).slice(2)}`

function money(amount, currency = 'USD') {
  if (amount == null || amount === '') return '--'
  try { return new Intl.NumberFormat('en', { style: 'currency', currency: currency || 'USD' }).format(Number(amount)) }
  catch { return `${currency || ''} ${amount}` }
}
const dateLabel = (value) => value ? new Date(`${value}T00:00:00`).toLocaleDateString('en', { month: 'short', day: 'numeric', year: 'numeric' }) : '--'

function Icon({ name, size = 18 }) {
  const paths = {
    grid: <><rect x="3" y="3" width="7" height="7" rx="1"/><rect x="14" y="3" width="7" height="7" rx="1"/><rect x="3" y="14" width="7" height="7" rx="1"/><rect x="14" y="14" width="7" height="7" rx="1"/></>,
    file: <><path d="M14 2H6a2 2 0 0 0-2 2v16a2 2 0 0 0 2 2h12a2 2 0 0 0 2-2V8z"/><path d="M14 2v6h6M8 13h8M8 17h6"/></>,
    search: <><circle cx="11" cy="11" r="8"/><path d="m21 21-4.35-4.35"/></>,
    upload: <><path d="M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4"/><path d="m17 8-5-5-5 5M12 3v12"/></>,
    chevron: <path d="m9 18 6-6-6-6"/>, close: <><path d="m18 6-12 12M6 6l12 12"/></>,
    check: <path d="m5 12 4 4L19 6"/>,
    alert: <><path d="M10.3 3.9 2.5 17.4A2 2 0 0 0 4.2 20h15.6a2 2 0 0 0 1.7-2.6L13.7 3.9a2 2 0 0 0-3.4 0Z"/><path d="M12 9v4m0 4h.01"/></>,
    moon: <path d="M20.9 13A9 9 0 0 1 11 3.1 9 9 0 1 0 20.9 13Z"/>,
    sun: <><circle cx="12" cy="12" r="4"/><path d="M12 2v2m0 16v2M4.93 4.93l1.42 1.42m11.3 11.3 1.42 1.42M2 12h2m16 0h2M4.93 19.07l1.42-1.42m11.3-11.3 1.42-1.42"/></>,
  }
  return <svg width={size} height={size} viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.7" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">{paths[name]}</svg>
}

function App() {
  const [invoices, setInvoices] = useState([])
  const [selected, setSelected] = useState(null)
  const [selectedEvidence, setSelectedEvidence] = useState(null)
  const [filter, setFilter] = useState('ALL')
  const [query, setQuery] = useState('')
  const [loading, setLoading] = useState(true)
  const [error, setError] = useState('')
  const [uploading, setUploading] = useState(false)
  const uploadLock = useRef(false)
  const uploadController = useRef(null)
  const acceptedUploadId = useRef(null)
  const invoicesRequest = useRef(0)
  const invoicesController = useRef(null)
  const [uploadStage, setUploadStage] = useState('')
  const [notice, setNotice] = useState('')
  const [noticeTone, setNoticeTone] = useState('info')
  const [untrackedProcessingId, setUntrackedProcessingId] = useState(null)
  const [deleting, setDeleting] = useState(false)
  const [downloadingReport, setDownloadingReport] = useState(false)
  const [theme, setTheme] = useState(() => localStorage.getItem('civic-ledger-theme') || 'light')

  useEffect(() => {
    document.documentElement.dataset.theme = theme
    localStorage.setItem('civic-ledger-theme', theme)
  }, [theme])

  const loadInvoices = useCallback(async () => {
    const requestId = ++invoicesRequest.current
    invoicesController.current?.abort()
    const controller = new AbortController()
    invoicesController.current = controller
    setLoading(true)
    setError('')
    try {
      const response = await fetch(`${API}/invoices`, { signal: controller.signal })
      if (!response.ok) throw new Error('Could not reach invoice service. Start the Java backend and refresh.')
      const rows = await response.json()
      if (requestId === invoicesRequest.current) setInvoices(rows)
    } catch (cause) { if (cause.name !== 'AbortError' && requestId === invoicesRequest.current) { setError(cause.message); setInvoices([]) } }
    finally { if (requestId === invoicesRequest.current) setLoading(false) }
  }, [])

  function notify(message, tone = 'info') { setNotice(message); setNoticeTone(tone) }

  function cancelUploadTracking() {
    uploadController.current?.abort(new DOMException('Stopped waiting for invoice processing.', 'AbortError'))
  }

  useEffect(() => {
    let mounted = true
    const timer = window.setTimeout(() => { if (mounted) loadInvoices() }, 0)
    return () => { mounted = false; window.clearTimeout(timer); invoicesController.current?.abort() }
  }, [loadInvoices])

  const counts = useMemo(() => ({
    total: invoices.length,
    ready: invoices.filter(invoice => invoice.status === 'READY').length,
    review: invoices.filter(invoice => ['REVIEW', 'EXTRACTION_INCOMPLETE'].includes(invoice.status)).length,
    failed: invoices.filter(invoice => invoice.status === 'EXTRACTION_FAILED').length,
    duplicate: invoices.filter(invoice => invoice.status === 'DUPLICATE').length,
  }), [invoices])
  const visible = invoices.filter(invoice => (filter === 'ALL' || invoice.status === filter)
    && `${invoice.vendorName || ''} ${invoice.invoiceNumber || ''}`.toLowerCase().includes(query.toLowerCase()))

  const evidenceRows = selected ? [
    ...Object.entries(selected.evidence || {}).filter(([, evidence]) => evidence).map(([field, evidence]) => ({ key: field, label: evidenceLabels[field] || field, evidence })),
    ...(selected.lineItems || []).flatMap((line, index) => Object.entries(line.evidence || {}).filter(([, evidence]) => evidence).map(([field, evidence]) => ({
      key: `lineItems[${index}].${field}`, label: `Line ${index + 1} - ${evidenceLabels[field] || field}`, evidence,
    }))),
  ] : []

  function inspectEvidence(field, label, evidence) {
    const lineMatch = field.match(/^lineItems\[(\d+)\](?:\.(.+))?$/)
    const line = lineMatch ? selected?.lineItems?.[Number(lineMatch[1])] : null
    const value = line ? line[lineMatch[2]] : selected?.[field]
    setSelectedEvidence({ field, label, hasExtractedValue: String(value ?? '').trim() !== '', ...(evidence || {}) })
  }

  async function upload(file) {
    if (!file) return
    if (uploadLock.current) return
    if (!/\.pdf$/i.test(file.name)) { notify('Choose a PDF invoice.', 'error'); return }
    if (file.size === 0) { notify('The selected file is empty.', 'error'); return }
    if (file.size > 15 * 1024 * 1024) { notify('File exceeds the 15 MB upload limit.', 'error'); return }
    uploadLock.current = true
    setUploading(true)
    setUploadStage('UPLOADING')
    notify('')
    setUntrackedProcessingId(null)
    const controller = new AbortController()
    uploadController.current = controller
    acceptedUploadId.current = null
    const deadline = window.setTimeout(() => controller.abort(new DOMException('Invoice processing wait timed out.', 'TimeoutError')), 180_000)
    const body = new FormData()
    body.append('file', file)
    try {
      const response = await fetch(`${API}/invoices/upload`, { method: 'POST', body, signal: controller.signal })
      const data = await response.json()
      if (!response.ok) throw new Error(data.error || 'Upload failed')
      acceptedUploadId.current = data.id
      setSelected(data)
      setSelectedEvidence(null)
      setInvoices(current => [data, ...current.filter(invoice => invoice.id !== data.id)])
      if (response.status === 200 && data.status !== 'PROCESSING') {
        notify('This exact document was already uploaded. Showing its existing result; Gemini was not called again.', 'success')
        return
      }
      if (data.status !== 'PROCESSING') {
        notify(data.extractionMessage || 'Invoice received. Review the extracted fields.', data.status === 'REVIEW' ? 'warning' : 'success')
        return
      }

      notify('Upload received. Gemini is processing the invoice in the background; this page will update when the review is ready.')
      setUploadStage(data.processingStage || 'READING_DOCUMENT')
      const pollingStarted = Date.now()
      let latest = data
      while (latest.status === 'PROCESSING' && Date.now() - pollingStarted < 180_000) {
        await new Promise((resolve, reject) => {
          const timer = window.setTimeout(resolve, 900)
          controller.signal.addEventListener('abort', () => { window.clearTimeout(timer); reject(controller.signal.reason) }, { once: true })
        })
        const progressResponse = await fetch(`${API}/invoices/${data.id}`, { signal: controller.signal })
        if (!progressResponse.ok) throw new Error('The invoice was accepted, but its processing status could not be refreshed. Use Refresh list to reopen it.')
        latest = await progressResponse.json()
        setSelected(current => current?.id === latest.id ? latest : current)
        setInvoices(current => [latest, ...current.filter(invoice => invoice.id !== latest.id)])
        setUploadStage(latest.processingStage || 'VERIFYING_CALCULATIONS')
      }
      if (latest.status === 'PROCESSING') {
        setUntrackedProcessingId(latest.id)
        notify('Waiting timed out. Invoice processing may continue in the background; refresh the list to check its latest status.', 'warning')
      } else {
        notify(latest.extractionMessage || 'Processing finished. Review the extracted fields and evidence.', latest.status === 'READY' ? 'success' : ['REVIEW', 'DUPLICATE'].includes(latest.status) ? 'warning' : 'info')
        setUploadStage('')
        fetch(`${API}/invoices`).then(response => response.ok ? response.json() : null).then(rows => { if (rows) setInvoices(rows) }).catch(() => {})
      }
    } catch (cause) {
      if (['AbortError', 'TimeoutError'].includes(cause.name) && acceptedUploadId.current) {
        setUntrackedProcessingId(acceptedUploadId.current)
        notify(cause.name === 'TimeoutError' ? 'Waiting timed out. The accepted invoice remains saved and may continue processing; refresh the list to check it.' : 'Stopped waiting. The accepted invoice remains saved and may continue processing; refresh the list to check it.', 'warning')
        loadInvoices()
      } else notify(cause.name === 'AbortError' || cause.name === 'TimeoutError' ? 'Upload was interrupted. Refresh the invoice list to confirm whether it was accepted.' : cause.message, 'error')
    } finally {
      window.clearTimeout(deadline)
      uploadController.current = null
      acceptedUploadId.current = null
      uploadLock.current = false
      setUploading(false)
      setUploadStage('')
    }
  }

  async function openInvoice(id) {
    try {
      const response = await fetch(`${API}/invoices/${id}`)
      if (!response.ok) throw new Error('Unable to load invoice details.')
      setUntrackedProcessingId(null)
      setSelected(await response.json())
      setSelectedEvidence(null)
    } catch (cause) { notify(cause.message, 'error') }
  }

  async function retryExtraction() {
    if (!selected?.extractionFailed || selected.status === 'PROCESSING') return
    try {
      const response = await fetch(`${API}/invoices/${selected.id}/retry-extraction`, { method: 'POST' })
      const data = await response.json()
      if (!response.ok) throw new Error(data.error || 'Unable to retry invoice extraction.')
      setSelected(data)
      setInvoices(current => [data, ...current.filter(invoice => invoice.id !== data.id)])
      setUploadStage(data.processingStage || 'READING_DOCUMENT')
      notify('Retrying extraction from the saved original. This uses the existing invoice record.', 'info')
      const started = Date.now()
      let latest = data
      while (latest.status === 'PROCESSING' && Date.now() - started < 180_000) {
        await new Promise(resolve => window.setTimeout(resolve, 900))
        const refreshed = await fetch(`${API}/invoices/${data.id}`)
        if (!refreshed.ok) throw new Error('Could not refresh the retry status.')
        latest = await refreshed.json()
        setSelected(current => current?.id === latest.id ? latest : current)
        setInvoices(current => [latest, ...current.filter(invoice => invoice.id !== latest.id)])
      }
      if (latest.status === 'PROCESSING') notify('Extraction is still running. Refresh the invoice to check its status.', 'warning')
      else notify(latest.extractionMessage || 'Extraction retry finished. Review the extracted fields and evidence.', latest.extractionFailed ? 'error' : latest.status === 'READY' ? 'success' : 'warning')
    } catch (cause) { notify(cause.message || 'Unable to retry invoice extraction.', 'error') }
    finally { setUploadStage('') }
  }

  async function saveInvoice() {
    try {
      const response = await fetch(`${API}/invoices/${selected.id}`, {
        method: 'PUT', headers: { 'Content-Type': 'application/json' }, body: JSON.stringify(selected),
      })
      const data = await response.json()
      if (!response.ok) throw new Error(data.error || 'Save failed')
      setSelected(data)
      await loadInvoices()
      notify('Changes saved. Java recalculated the verification checks.', 'success')
      return data
    } catch (cause) { notify(cause.message, 'error'); return false }
  }

  async function downloadAuditReport() {
    if (!selected || downloadingReport || selected.status === 'PROCESSING') return
    setDownloadingReport(true)
    try {
      const saved = await saveInvoice()
      if (!saved) return
      notify('Preparing the audit report from the latest saved invoice data.')
      const response = await fetch(auditReportUrl(saved.id))
      if (!response.ok) {
        let message = 'Could not generate the audit report.'
        try { message = (await response.json()).error || message } catch { /* Keep the safe fallback for non-JSON errors. */ }
        throw new Error(message)
      }
      const report = await response.blob()
      const objectUrl = URL.createObjectURL(report)
      const anchor = document.createElement('a')
      const filePart = (saved.invoiceNumber || `invoice-${saved.id}`).replace(/[^a-z0-9._-]/gi, '_')
      anchor.href = objectUrl
      anchor.download = `invoice-audit-${filePart}.pdf`
      document.body.append(anchor)
      anchor.click()
      anchor.remove()
      window.setTimeout(() => URL.revokeObjectURL(objectUrl), 1000)
      notify('Audit report downloaded from the latest saved invoice data.', 'success')
    } catch (cause) { notify(cause.message || 'Could not download the audit report.', 'error') }
    finally { setDownloadingReport(false) }
  }

  async function markReviewed() {
    try {
      if (!await saveInvoice()) return
      const response = await fetch(`${API}/invoices/${selected.id}/mark-reviewed`, { method: 'POST' })
      const data = await response.json()
      if (!response.ok) throw new Error(data.error || 'Unable to mark invoice reviewed.')
      setSelected(data)
      await loadInvoices()
      notify('Marked as reviewed by the clerk. No payment or approval was authorized.', 'success')
    } catch (cause) { notify(cause.message, 'error') }
  }

  async function deleteSelected() {
    if (!selected || deleting) return
    const vendor = selected.vendorName || 'Unknown vendor'
    const number = selected.invoiceNumber || 'Number not found'
    if (!window.confirm(`Permanently delete the invoice for ${vendor} (invoice ${number}) and its exclusively owned PDF? This cannot be undone.`)) return
    setDeleting(true)
    try {
      const response = await fetch(`${API}/invoices/${selected.id}`, { method: 'DELETE' })
      const data = await response.json()
      if (!response.ok) throw new Error(data.error || 'Unable to delete invoice.')
      const id = selected.id
      setSelected(null)
      setSelectedEvidence(null)
      setInvoices(current => current.filter(invoice => invoice.id !== id))
      notify(data.message || 'Invoice deleted.', data.fileDeleted === false ? 'warning' : 'success')
      await loadInvoices()
    } catch (cause) { notify(cause.message, 'error') }
    finally { setDeleting(false) }
  }

  const displayFields = [
    ['Vendor name', 'vendorName'], ['Vendor address', 'vendorAddress'], ['Vendor GSTIN', 'vendorGstin'],
    ['Buyer name', 'buyerName'], ['Buyer address', 'buyerAddress'], ['Buyer GSTIN', 'buyerGstin'], ['Invoice number', 'invoiceNumber'],
    ['Invoice date', 'invoiceDate', 'date'], ['Due date', 'dueDate', 'date'], ['Purchase order number', 'purchaseOrderNumber'],
    ['Currency', 'currency'], ['Subtotal', 'subtotal', 'number'], ['Discount', 'discount', 'number'],
    ['Discount rate (%)', 'discountRate', 'number'], ['Taxable value', 'taxableValue', 'number'], ['Tax rate (%)', 'taxRate', 'number'],
    ['CGST', 'cgst', 'number'], ['SGST', 'sgst', 'number'], ['IGST', 'igst', 'number'],
    ['Total tax', 'tax', 'number'], ['Shipping', 'shipping', 'number'], ['Grand total', 'grandTotal', 'number'], ['Payment details', 'paymentDetails'],
  ]

  return <div className="app-shell">
    <aside className="sidebar">
      <div className="brand"><div className="brand-mark">C</div><div><strong>Civic Ledger</strong><span>FINANCE WORKSPACE</span></div></div>
      <div className="workspace-label">WORKSPACE</div>
      <button className="nav-item active"><Icon name="grid"/> Overview</button>
      <button className="nav-item" onClick={() => { setFilter('ALL'); document.getElementById('invoices')?.scrollIntoView({ behavior: 'smooth' }) }}><Icon name="file"/> All invoices</button>
      <div className="side-bottom"><div className="user-avatar">JD</div><div className="user-meta"><strong>Jordan Davis</strong><span>Finance clerk</span></div><span className="online-dot"/></div>
    </aside>

    <main className="main-content">
      <header className="topbar">
        <div className="breadcrumbs">Finance <span>/</span> <strong>Invoice overview</strong></div>
        <div className="top-right"><span className="secure-label"><span/> Local workspace</span>
          <button className="theme-toggle" type="button" onClick={() => setTheme(theme === 'dark' ? 'light' : 'dark')} aria-label={`Switch to ${theme === 'dark' ? 'light' : 'dark'} mode`} title={`Switch to ${theme === 'dark' ? 'light' : 'dark'} mode`}><Icon name={theme === 'dark' ? 'sun' : 'moon'} size={17}/><span>{theme === 'dark' ? 'Light' : 'Dark'} mode</span></button>
          <div className="avatar-small">JD</div>
        </div>
      </header>

      <section className="page-heading"><div><div className="eyebrow">CITY FINANCE - INVOICE MANAGEMENT</div><h1>Invoice overview</h1><p>Review incoming invoices and keep your records in order.</p></div>
        <label className={`primary-button ${uploading ? 'disabled' : ''}`} aria-disabled={uploading}><Icon name="upload"/>{uploading ? 'Processing invoice...' : 'Upload invoice'}<input type="file" accept=".pdf,application/pdf" onChange={event => { upload(event.target.files?.[0]); event.target.value = '' }} disabled={uploading}/></label>
      </section>
      {notice && <div className={`notice ${noticeTone}`} role="status"><span>{notice}</span><button onClick={() => setNotice('')} aria-label="Dismiss"><Icon name="close" size={16}/></button></div>}
      {uploading && <ProcessingProgress stage={uploadStage || 'UPLOADING'} onCancel={cancelUploadTracking}/>}

      <section className="stat-grid">
        <Stat title="Invoices processed" value={counts.total} caption="All time" icon="file" tone="blue"/>
        <Stat title="Ready for review" value={counts.ready} caption="Checks passed" icon="check" tone="green"/>
        <Stat title="Needs human review" value={counts.review} caption="Requires attention" icon="alert" tone="amber"/>
        <Stat title="Extraction failed" value={counts.failed} caption="Retry or enter fields" icon="alert" tone="rose"/>
        <Stat title="Potential duplicates" value={counts.duplicate} caption="Needs verification" icon="alert" tone="rose"/>
      </section>

      <section className="table-card" id="invoices">
        <div className="table-header"><div><h2>Recent invoices</h2><p>Your latest invoice submissions and their review status.</p></div>
          <div className="table-actions"><div className="search-box"><Icon name="search" size={16}/><input value={query} onChange={event => setQuery(event.target.value)} placeholder="Search invoices" aria-label="Search invoices"/></div>
            <select value={filter} onChange={event => setFilter(event.target.value)} aria-label="Filter by status"><option value="ALL">All statuses</option><option value="PROCESSING">Processing</option><option value="EXTRACTION_FAILED">Extraction failed</option><option value="EXTRACTION_INCOMPLETE">Extraction incomplete</option><option value="READY">Ready for review</option><option value="REVIEW">Needs human review</option><option value="DUPLICATE">Potential duplicate</option></select>
          </div>
        </div>
        {error && <div className="empty-state"><div className="empty-icon"><Icon name="alert"/></div><strong>Backend connection unavailable</strong><span>{error}</span><button className="secondary-button" onClick={loadInvoices}>Retry connection</button></div>}
        {!error && loading && <div className="loading-state"><span className="spinner"/>Loading invoices...</div>}
        {!error && !loading && <div className="table-scroll"><table><thead><tr><th>VENDOR</th><th>INVOICE #</th><th>INVOICE DATE</th><th>AMOUNT</th><th>STATUS</th><th/></tr></thead>
          <tbody>{visible.map(invoice => <tr key={invoice.id} onClick={() => openInvoice(invoice.id)}><td><div className="vendor-cell"><div className="vendor-icon"><Icon name="file" size={14}/></div><strong>{invoice.vendorName || 'Unknown vendor'}</strong></div></td><td className="muted-cell">{invoice.invoiceNumber || '--'}</td><td className="muted-cell">{dateLabel(invoice.invoiceDate)}</td><td className="amount-cell">{money(invoice.grandTotal, invoice.currency)}</td><td><Status status={invoice.status}/></td><td className="row-chevron"><Icon name="chevron" size={16}/></td></tr>)}</tbody>
          </table>{visible.length === 0 && <div className="empty-state compact"><strong>{invoices.length ? 'No invoices match your filters' : 'No invoices yet'}</strong><span>Upload an invoice to begin review.</span></div>}</div>}
        <div className="table-footer"><span>Showing {visible.length} of {invoices.length} invoices</span><button className="text-button" onClick={loadInvoices}>Refresh list</button></div>
      </section>
      <footer className="footer"><span>Copyright 2026 City Finance Department</span><span>Invoice review workspace <i/> Originals stored locally</span></footer>
    </main>

    {selected && <div className="overlay" onMouseDown={event => { if (event.target === event.currentTarget) setSelected(null) }}>
      <aside className="detail-panel">
        <div className="panel-head"><div><span className="eyebrow">INVOICE REVIEW</span><h2>{selected.vendorName || 'Invoice details'}</h2><span className="panel-subtitle">{selected.invoiceNumber || 'Number not found'}</span></div><button className="icon-button" onClick={() => setSelected(null)} aria-label="Close details"><Icon name="close"/></button></div>
        <div className="panel-status"><Status status={selected.status}/><span>Review status is advisory. Payment and approval remain separate decisions.</span></div>
        {selected.status === 'PROCESSING' && selected.id !== untrackedProcessingId && <ProcessingProgress stage={selected.processingStage || 'READING_DOCUMENT'} compact onCancel={uploading ? cancelUploadTracking : undefined}/>}
        {selected.status === 'PROCESSING' && selected.id === untrackedProcessingId && <div className="extraction-note warning">Status tracking is paused; the backend may still be processing this invoice. Refresh the invoice list to check again.</div>}
        {selected.extractionMessage && <div className={`extraction-note ${selected.extractionFailed ? 'error' : selected.status === 'READY' ? 'success' : ['REVIEW', 'DUPLICATE'].includes(selected.status) ? 'warning' : 'info'}`}><Icon name={selected.status === 'READY' ? 'check' : 'alert'} size={16}/><span>{selected.extractionMessage}{selected.extractionFailed && <><br/>No invoice fields were inferred. You can retry using the saved original.</>}</span>{selected.extractionFailed && <button className="secondary-button" type="button" onClick={retryExtraction}>Retry extraction</button>}</div>}

        <div className="invoice-preview"><div className="preview-top"><span>ORIGINAL DOCUMENT</span><div className="preview-actions"><button type="button" className="report-button" disabled={downloadingReport || selected.status === 'PROCESSING'} onClick={downloadAuditReport}>{downloadingReport ? 'Generating PDF…' : 'Download Audit Report (PDF)'}</button><a href={originalInvoiceUrl(selected.storedFileName)} target="_blank" rel="noreferrer">Open Original Invoice</a><a href={originalInvoiceUrl(selected.storedFileName)} download={selected.originalFileName || 'original-invoice'}>Download original</a></div></div>
          {selected.mimeType?.startsWith('image/') ? <img src={originalInvoiceUrl(selected.storedFileName)} alt="Uploaded invoice"/> : <iframe key={selectedEvidence?.sourcePage || 1} className="pdf-iframe" src={`${originalInvoiceUrl(selected.storedFileName)}#page=${selectedEvidence?.sourcePage || 1}`} title={`Original invoice: ${selected.originalFileName}`}/ >}
        </div>

        <section className="evidence-card"><div className="evidence-heading"><div><h3>Source evidence</h3><span>Choose a field to inspect its source in the original.</span></div><span className="evidence-page">{selectedEvidence?.sourcePage ? `Page ${selectedEvidence.sourcePage}` : 'No page selected'}</span></div>
          {selectedEvidence ? <div className="evidence-quote"><strong>{selectedEvidence.label}</strong><blockquote>{selectedEvidence.sourceText || (selectedEvidence.hasExtractedValue ? 'A value was extracted, but no source quote was returned. Verify it against the original invoice.' : 'No value was extracted. The information may be absent or may not have been recognized; inspect the original before concluding.')}</blockquote>{selectedEvidence.sourceText && <div className="evidence-meta"><span>Confidence: <b>{selectedEvidence.confidence || 'uncertain'}</b></span><span>{selectedEvidence.sourceVerified ? 'Quote supports value and matched PDF text' : selectedEvidence.method === 'AI_IMAGE_QUOTE' ? 'AI image quote - clerk confirmation required' : 'Source quote does not verify this value'}</span></div>}<span className="evidence-meta">{selectedEvidence.boundingBox ? 'Text region coordinates available' : 'Exact text coordinates are unavailable.'}</span></div> : <p className="evidence-empty">Click an evidence link beside a field to view its quote and page.</p>}
        </section>

        <div className="form-section-title"><div><h3>Extracted information</h3><span>Edit fields to correct extraction.</span></div><span className="editable-tag">EDITABLE</span></div>
        <div className="edit-grid">{displayFields.map(([label, key, type]) => { const evidence = selected.evidence?.[key]; const hasValue = String(selected[key] ?? '').trim() !== ''; return <div className="field" key={key}><button className="field-evidence" type="button" onClick={() => inspectEvidence(key, label, evidence)} title={!hasValue ? 'No value was extracted; check the source before concluding the information is absent.' : evidence?.sourceText ? 'Open the quoted source page.' : 'A value was extracted, but its source quote is missing.'}>{label}<span>{evidence?.sourceText ? 'View evidence' : hasValue ? 'Missing evidence' : 'Not extracted'}</span></button><input aria-label={label} type={type || 'text'} step={type === 'number' ? '0.01' : undefined} value={selected[key] ?? ''} disabled={selected.status === 'PROCESSING'} onChange={event => setSelected({ ...selected, [key]: event.target.value })}/></div> })}</div>

        <div className="line-items"><div className="line-head"><h3>Line items</h3><button className="add-line" onClick={() => setSelected({ ...selected, lineItems: [...(selected.lineItems || []), { id: makeId(), description: '', hsnSac: '', quantity: '', unitPrice: '', amount: '', evidence: {} }] })}>+ Add line</button></div>
          {(selected.lineItems || []).map((line, index) => <div className="line-item-editor" key={line.id || index}><div className="line-row">
            <input aria-label={`Line ${index + 1} description`} placeholder="Description" value={line.description || ''} onChange={event => { const rows = [...selected.lineItems]; rows[index] = { ...line, description: event.target.value }; setSelected({ ...selected, lineItems: rows }) }}/>
            <input aria-label={`Line ${index + 1} HSN/SAC`} placeholder="HSN/SAC" value={line.hsnSac || ''} onChange={event => { const rows = [...selected.lineItems]; rows[index] = { ...line, hsnSac: event.target.value }; setSelected({ ...selected, lineItems: rows }) }}/>
            <input aria-label={`Line ${index + 1} quantity`} type="number" placeholder="Qty" value={line.quantity ?? ''} onChange={event => { const rows = [...selected.lineItems]; rows[index] = { ...line, quantity: event.target.value }; setSelected({ ...selected, lineItems: rows }) }}/>
            <input aria-label={`Line ${index + 1} unit price`} type="number" step="0.01" placeholder="Unit price" value={line.unitPrice ?? ''} onChange={event => { const rows = [...selected.lineItems]; rows[index] = { ...line, unitPrice: event.target.value }; setSelected({ ...selected, lineItems: rows }) }}/>
            <input aria-label={`Line ${index + 1} amount`} type="number" step="0.01" placeholder="Amount" value={line.amount ?? ''} onChange={event => { const rows = [...selected.lineItems]; rows[index] = { ...line, amount: event.target.value }; setSelected({ ...selected, lineItems: rows }) }}/>
            <button className="line-evidence" type="button" onClick={() => inspectEvidence(`lineItems[${index}]`, `Line ${index + 1}`, line.evidence?.amount || line.evidence?.description)}>Evidence</button>
            <button onClick={() => setSelected({ ...selected, lineItems: selected.lineItems.filter((_, rowIndex) => rowIndex !== index) })} aria-label="Remove line">x</button>
          </div><small className="line-validation">{line.calculatedAmount ? `Java calculated ${money(line.calculatedAmount, selected.currency)}; extracted ${money(line.amount, selected.currency)}; discrepancy ${money(line.amountDiscrepancy, selected.currency)}` : 'Java line calculation unavailable until quantity and unit price are present.'}</small></div>)}
        </div>

        <section className="evidence-list"><div className="line-head"><h3>Evidence by extracted field</h3><span>{evidenceRows.length} source entries</span></div>
          {evidenceRows.length ? evidenceRows.map(row => <button key={row.key} className="evidence-row" type="button" onClick={() => inspectEvidence(row.key, row.label, row.evidence)}><span className={`evidence-dot ${row.evidence?.sourceVerified ? 'verified' : 'pending'}`}/><span><strong>{row.label}</strong><small>{row.evidence?.sourceText || 'Source quote unavailable'}</small></span><em>{row.evidence?.sourcePage ? `p. ${row.evidence.sourcePage}` : '--'}</em></button>) : <p className="evidence-empty">No source quotes were returned. Check extracted values against the original document.</p>}
        </section>

        <section className="checks"><div className="verification-title"><div><h3>Independent Java validation</h3><span>Calculated taxable value: {money(selected.calculations?.taxableValue, selected.currency)} · calculated tax: {money(selected.calculations?.taxAmount, selected.currency)} · calculated total: {money(selected.calculations?.grandTotal, selected.currency)}</span></div><Status status={selected.status}/></div>
          {(selected.verification?.checks || []).map((check, index) => <div className="check-row" key={index}><span className={check.passed ? 'check-ok' : 'check-warn'}><Icon name={check.passed ? 'check' : 'alert'} size={15}/></span><span>{check.message}</span></div>)}
        </section>
        <div className="panel-footer"><span className="reviewed-state">{selected.clerkReviewed ? `Reviewed ${selected.reviewedAt ? new Date(selected.reviewedAt).toLocaleString() : ''}` : 'Clerk review only - no payment authorization'}</span><button className="danger-button" disabled={deleting || selected.status === 'PROCESSING'} onClick={deleteSelected}>{deleting ? 'Deleting…' : 'Delete invoice'}</button><button className="secondary-button" onClick={() => setSelected(null)}>Close</button><button className="secondary-button" disabled={selected.clerkReviewed || selected.status === 'PROCESSING'} onClick={markReviewed}>{selected.clerkReviewed ? 'Reviewed' : 'Mark reviewed'}</button><button className="primary-button" disabled={selected.status === 'PROCESSING'} onClick={saveInvoice}>Save changes</button></div>
      </aside>
    </div>}
  </div>
}

function Stat({ title, value, caption, icon, tone }) {
  return <article className="stat-card"><div className={`stat-icon ${tone}`}><Icon name={icon} size={19}/></div><div className="stat-title">{title}</div><div className="stat-value">{value}</div><div className="stat-caption">{caption}</div></article>
}
function Status({ status }) { return <span className={`status-pill ${String(status || 'REVIEW').toLowerCase()}`}><i/>{statusLabel(status)}</span> }

function ProcessingProgress({ stage, compact = false, onCancel }) {
  const current = Math.max(0, processingSteps.findIndex(step => step.key === stage))
  return <section className={`processing-progress ${compact ? 'compact' : ''}`} aria-live="polite" aria-label="Invoice processing progress">
    <div className="processing-title"><span className="spinner"/><div><strong>{processingSteps[current]?.label || 'Processing invoice'}</strong><small>Keep this review open while extraction and Java checks finish.</small></div>{onCancel && <button className="text-button" type="button" onClick={onCancel}>Stop waiting</button>}</div>
    <ol>{processingSteps.map((step, index) => <li key={step.key} className={index < current ? 'complete' : index === current ? 'active' : ''}><span>{index < current ? '✓' : index + 1}</span>{step.label}</li>)}</ol>
  </section>
}

export default App
