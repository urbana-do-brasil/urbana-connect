import type { CanonicalMessage } from '../api/contracts';

export type OperatorAttendanceStatus = 'WAITING' | 'ASSUMED';

export interface OperatorQueueItem {
  contactId: string;
  status: OperatorAttendanceStatus;
  reason: string | null;
  serviceType: string | null;
  commercialStage: string | null;
  paymentStatus: string | null;
  updatedAt: string;
  assumedAt: string | null;
}

export interface OperatorQueue {
  conversations: OperatorQueueItem[];
  waitingCount: number;
}

export interface OperatorConversation {
  id: string;
  contactId: string;
  mode: 'AI' | 'HUMAN';
  commercialStage: string;
  selectedService: string | null;
  termsStatus: string;
  paymentStatus: string;
  handoffReason: string | null;
  createdAt: string;
  updatedAt: string;
  version: number;
}

export interface OperatorHistory {
  contactId: string;
  ownership: 'URBA' | 'HUMAN';
  status: OperatorAttendanceStatus;
  assumedAt: string | null;
  conversation: OperatorConversation;
  messages: CanonicalMessage[];
}

export interface OperatorReceipt {
  contactId?: string;
  eventId?: string;
  status: string;
  duplicate?: boolean;
  message?: string | null;
  assumedAt?: string | null;
  resumeId?: string | null;
  ownership?: 'URBA' | 'HUMAN';
  customerMessage?: string | null;
}

export interface OperatorApi {
  queue(): Promise<OperatorQueue>;
  history(contactId: string): Promise<OperatorHistory>;
  assume(contactId: string): Promise<OperatorReceipt>;
  send(contactId: string, idempotencyKey: string, text: string): Promise<OperatorReceipt>;
  returnToUrba(contactId: string, idempotencyKey: string, expectedVersion: number): Promise<OperatorReceipt>;
}
