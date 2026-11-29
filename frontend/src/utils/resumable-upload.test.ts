/// <reference types="node" />
import { createHash, webcrypto } from 'node:crypto'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { uploadResumableFile } from './resumable-upload'

const { completeUploadSession, getUploadSession, startUploadSession, uploadSessionPart } = vi.hoisted(() => ({
  completeUploadSession: vi.fn(), getUploadSession: vi.fn(), startUploadSession: vi.fn(), uploadSessionPart: vi.fn(),
}))
vi.mock('../api/files', () => ({ completeUploadSession, getUploadSession, startUploadSession, uploadSessionPart }))

const config = { enabled: true, partSize: 4, maxFileSize: 32 }
const file = new File(['abcdefghijk'], 'lecture.txt')
const result = { fileId: 81, fileMd5: 'example', originalName: file.name, fileSize: file.size, fileExt: 'txt', secondUpload: false }
const hash = (algorithm: string, value: string) => createHash(algorithm).update(value).digest('hex')

function callbacks() {
  return { preparing: vi.fn(), progress: vi.fn(), session: vi.fn(), completing: vi.fn() }
}

beforeEach(() => {
  vi.clearAllMocks()
  vi.stubGlobal('crypto', webcrypto)
  completeUploadSession.mockResolvedValue(result)
  uploadSessionPart.mockImplementation(async (_id, _index, part: Blob, _hash, _signal, progress) => progress(part.size))
})

afterEach(() => vi.unstubAllGlobals())

describe('uploadResumableFile', () => {
  it('submits ordered digests and uploads only missing parts with a shared cancellation signal', async () => {
    startUploadSession.mockResolvedValue({ sessionId: 'resume-id', state: 0, uploadedParts: [0] })
    const signal = new AbortController().signal
    const events = callbacks()
    await expect(uploadResumableFile(file, config, signal, events)).resolves.toEqual(result)

    expect(startUploadSession).toHaveBeenCalledWith({
      fileName: file.name, fileSize: 11, fileMd5: hash('md5', 'abcdefghijk'),
      partSha256: ['abcd', 'efgh', 'ijk'].map((part) => hash('sha256', part)),
    }, signal)
    expect(uploadSessionPart.mock.calls.map((call) => [call[0], call[1], (call[2] as Blob).size, call[4]])).toEqual([
      ['resume-id', 1, 4, signal], ['resume-id', 2, 3, signal],
    ])
    expect(completeUploadSession).toHaveBeenCalledWith('resume-id', signal)
    expect(events.progress).toHaveBeenCalledWith(99)
  })

  it('stops before completion when the active upload is aborted', async () => {
    startUploadSession.mockResolvedValue({ sessionId: 'pause-id', state: 0, uploadedParts: [] })
    const controller = new AbortController()
    const events = callbacks()
    events.session.mockImplementation(() => controller.abort())

    await expect(uploadResumableFile(file, config, controller.signal, events)).rejects.toHaveProperty('name', 'AbortError')
    expect(uploadSessionPart).not.toHaveBeenCalled()
    expect(completeUploadSession).not.toHaveBeenCalled()
  })
})
