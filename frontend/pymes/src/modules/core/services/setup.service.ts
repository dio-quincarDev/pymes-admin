import { api } from 'src/boot/axios'
import type { SetupInfo } from '../types'

export const setupService = {
  get() {
    return api.get<SetupInfo>('/core/setup')
  },
  completeOnboarding(industry: string) {
    return api.post<SetupInfo>('/core/setup/onboarding', { industry })
  },
  preview(industry: string) {
    return api.get<SetupInfo>(`/core/setup/preview/${industry}`)
  },
}
