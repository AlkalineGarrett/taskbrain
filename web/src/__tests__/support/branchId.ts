/**
 * Test helper for Firestore-style auto-ID shape: 20 alphanumeric characters.
 * Generated IDs are real branch IDs; this shape check does not establish persistence.
 */
export function isAllocatedBranchId(id: string | null | undefined): boolean {
  return typeof id === 'string' && /^[A-Za-z0-9]{20}$/.test(id)
}
