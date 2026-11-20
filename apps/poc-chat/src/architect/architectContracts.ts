export type BriefingStatus = 'DRAFT' | 'AWAITING_REVIEW' | 'APPROVED' | 'CHANGES_REQUESTED';

export type CorrectionField = 'ENVIRONMENT_NAME' | 'MEASUREMENTS' | 'NOTES' | 'PHOTOS' | 'VIDEO';

export const CORRECTION_FIELD_OPTIONS: ReadonlyArray<{
  value: CorrectionField;
  label: string;
}> = [
  { value: 'ENVIRONMENT_NAME', label: 'Ambiente' },
  { value: 'MEASUREMENTS', label: 'Medidas (largura, comprimento e pé-direito)' },
  { value: 'NOTES', label: 'Observações' },
  { value: 'PHOTOS', label: 'Fotos' },
  { value: 'VIDEO', label: 'Vídeo' },
];

export function correctionFieldLabel(field: CorrectionField): string {
  return CORRECTION_FIELD_OPTIONS.find((option) => option.value === field)?.label ?? field;
}

export interface ArchitectQueueItem {
  briefingId: string;
  status: BriefingStatus;
  serviceType: string;
  serviceName: string;
  environmentName: string | null;
  submittedAt: string;
  revision: number;
  photoCount: number;
}

export interface ArchitectQueue {
  items: ArchitectQueueItem[];
  waitingCount: number;
}

export interface ArchitectAttachment {
  id: string;
  kind: 'PHOTO' | 'VIDEO';
  contentType: string;
  size: number;
  url: string;
}

export interface ArchitectBriefing {
  briefingId: string;
  serviceType: string;
  serviceName: string;
  status: BriefingStatus;
  submittedAt: string | null;
  reviewedAt: string | null;
  reviewedBy: string | null;
  missingItems: string[];
  correctionFields: CorrectionField[];
  revision: number;
  readyForScheduling: boolean;
  duplicate: boolean;
  deliveryDate?: string | null;
  supportEndsOn?: string | null;
  retentionStatus?: string | null;
  draft: {
    environmentName: string | null;
    widthMeters: number | null;
    lengthMeters: number | null;
    ceilingMeters: number | null;
    notes: string | null;
    updatedAt: string | null;
  };
  attachments: ArchitectAttachment[];
  requirements: {
    minPhotos: number;
    maxPhotos: number;
    maxVideos: number;
    videoRequired: boolean;
    measurementsRequired: boolean;
  };
}

export type SchedulingDeliveryStatus = 'QUEUED' | 'SENT' | 'HANDOFF_READY';

export interface ArchitectSchedulingItem {
  id: string;
  briefingId: string;
  briefingRevision: number;
  chargeId: string;
  contractingUnitId: string;
  serviceType: string;
  serviceName: string;
  environmentName: string | null;
  bookingUrl: string;
  deliveryStatus: SchedulingDeliveryStatus;
  queuedAt: string;
  sentAt: string | null;
  handoffReadyAt: string | null;
  deliveryBlockedReason: string | null;
  lastAttemptAt: string | null;
  deliveryAttempts: number;
  handoffReady: boolean;
}

export interface ArchitectSchedulingQueue {
  items: ArchitectSchedulingItem[];
  queuedCount: number;
  handoffReadyCount: number;
}

export interface ArchitectDelivery {
  briefingId: string;
  deliveryDate: string;
  supportEndsOn: string;
  retentionStatus: string;
  duplicate: boolean;
}

export type ReviewDecision = 'APPROVED' | 'CHANGES_REQUESTED';

export interface ArchitectApi {
  queue(): Promise<ArchitectQueue>;
  schedulingQueue(): Promise<ArchitectSchedulingQueue>;
  view(briefingId: string): Promise<ArchitectBriefing>;
  review(briefingId: string, decision: ReviewDecision, missingItems?: string[],
         correctionFields?: CorrectionField[]): Promise<ArchitectBriefing>;
  recordDelivery(briefingId: string, deliveryDate: string): Promise<ArchitectDelivery>;
  file(briefingId: string, fileId: string): Promise<Blob>;
}
