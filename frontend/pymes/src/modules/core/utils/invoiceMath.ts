// ponytail: pure invoice math — same rule as InvoiceCalculator.java: discount before ITBMS, HALF_UP to 2 decimals per-item so sum(filas)==total
export function calcNeto(cantidad: number | null, valor: number | null, descuentoPct: number | null): number {
  const q = cantidad || 0
  const v = valor || 0
  const d = descuentoPct || 0
  if (!q || !v) return 0
  return Math.round(q * v * (1 - d / 100) * 100) / 100
}

export function calcItbms(neto: number, tasa: number | null | undefined): number {
  const t = tasa ?? 0
  if (t === 0 || !neto) return 0
  // HALF_UP to 2 decimals — matches backend BigDecimal.setScale(2, HALF_UP)
  return Math.round((neto * t) / 100 * 100) / 100
}

export function calcBreakdown(items: { cantidad: number | null; valor: number | null; descuento: number; itbmsTasa: number }[]) {
  let exento = 0
  let gravado = 0
  let itbms = 0
  for (const it of items) {
    const neto = calcNeto(it.cantidad, it.valor, it.descuento)
    if (!neto) continue
    const tasa = it.itbmsTasa ?? 0
    if (tasa === 0) exento += neto
    else {
      gravado += neto
      itbms += calcItbms(neto, tasa)
    }
  }
  // integer cents so the receipt always sums: subtotal + itbms == total
  const ex = Math.round(exento * 100)
  const gr = Math.round(gravado * 100)
  const it = Math.round(itbms * 100)
  return {
    exento: ex / 100,
    gravado: gr / 100,
    itbms: it / 100,
    subtotal: (ex + gr) / 100,
    total: (ex + gr + it) / 100,
  }
}
