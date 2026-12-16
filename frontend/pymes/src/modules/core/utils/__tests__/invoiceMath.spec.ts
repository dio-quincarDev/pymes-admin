import { describe, expect, it } from 'vitest';
import { calcBreakdown } from '../invoiceMath';

const item = (cantidad: number, valor: number, descuento = 0, itbmsTasa = 0) => ({
  cantidad,
  valor,
  descuento,
  itbmsTasa,
});

describe('calcBreakdown', () => {
  it('recibo: subtotal + itbms suman el total en centavos exactos', () => {
    const b = calcBreakdown([item(3, 3.95, 0, 7), item(6, 1.12, 0, 7), item(2, 5.8)]);
    expect(b.subtotal).toBe(30.17);
    expect(b.itbms).toBe(1.3);
    expect(b.total).toBe(31.47);
    expect(Math.round(b.subtotal * 100) + Math.round(b.itbms * 100)).toBe(Math.round(b.total * 100));
  });

  it('todo exento: itbms 0 y el total es el subtotal', () => {
    const b = calcBreakdown([item(2, 50)]);
    expect(b.itbms).toBe(0);
    expect(b.subtotal).toBe(100);
    expect(b.total).toBe(100);
  });
});
