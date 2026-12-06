import { api } from 'src/boot/axios'
import type { Patrimonio, PatrimonioRequest } from '../types'

export const patrimonioService = {
  get() {
    return api.get<Patrimonio>('/core/patrimonio')
  },
  update(data: PatrimonioRequest) {
    return api.put<Patrimonio>('/core/patrimonio', data)
  },
}
