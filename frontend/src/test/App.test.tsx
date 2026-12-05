import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { AppRoutes } from '../App';
import { AuthProvider } from '../auth/AuthContext';
import { TOKEN_STORAGE_KEY } from '../api/client';

const RID = 'a'.repeat(64);
const PEER_A = '12D3KooWG6eQWbVMG28MyvuZtCHDRGVPwrQytNQAJDTt1SigYKNd';

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(body === undefined ? null : JSON.stringify(body), {
    status,
    headers: { 'Content-Type': 'application/json' },
  });
}

function renderApp(initialEntries: string[] = ['/']) {
  return render(
    <MemoryRouter initialEntries={initialEntries}>
      <AuthProvider>
        <AppRoutes />
      </AuthProvider>
    </MemoryRouter>
  );
}

describe('PeerForge Frontend', () => {
  beforeEach(() => {
    localStorage.clear();
    vi.restoreAllMocks();
  });

  it('redirects unauthenticated users to /login and supports login + register', async () => {
    const fetchMock = vi.spyOn(globalThis, 'fetch').mockImplementation(async (input) => {
      const url = String(input);
      if (url.endsWith('/api/v1/auth/register')) {
        return jsonResponse(
          { username: 'alice', role: 'USER', createdAt: '2026-12-06T00:00:00Z' },
          201
        );
      }
      if (url.endsWith('/api/v1/auth/login')) {
        return jsonResponse({
          token: 'jwt-alice-123',
          tokenType: 'Bearer',
          username: 'alice',
          expiresIn: 86400,
        });
      }
      if (url.endsWith('/api/v1/auth/me')) {
        return jsonResponse({
          username: 'alice',
          role: 'USER',
          createdAt: '2026-12-06T00:00:00Z',
        });
      }
      if (url.endsWith('/api/v1/repositories')) {
        return jsonResponse([]);
      }
      if (url.endsWith('/api/v1/p2p/status')) {
        return jsonResponse({ peerId: PEER_A, listenAddrs: [], connectedPeers: [] });
      }
      return jsonResponse({ status: 404, error: 'Not Found', message: 'Not found' }, 404);
    });

    renderApp(['/']);

    // Redirected to /login
    expect(await screen.findByText(/sign in to peerforge/i)).toBeInTheDocument();
    const guideLink = screen.getByRole('link', {
      name: /read \/ download peerforge guide \(pdf\)/i,
    });
    expect(guideLink).toHaveAttribute('href', '/peerforge-guide.pdf');

    // Navigate to /register and create account
    const user = userEvent.setup();
    await user.click(screen.getByRole('link', { name: /register/i }));
    expect(await screen.findByText(/create peerforge account/i)).toBeInTheDocument();

    await user.type(screen.getByLabelText(/username/i), 'alice');
    await user.type(screen.getByLabelText(/password/i), 'alicePass123');
    await user.click(screen.getByRole('button', { name: /register/i }));

    expect(await screen.findByRole('heading', { name: /^repositories$/i })).toBeInTheDocument();
    expect(localStorage.getItem(TOKEN_STORAGE_KEY)).toBe('jwt-alice-123');
    expect(fetchMock).toHaveBeenCalled();
  });

  it('auto-fills creatorPeerId on dashboard and creates repository', async () => {
    localStorage.setItem(TOKEN_STORAGE_KEY, 'jwt-alice-123');

    const createdRepo = {
      rid: RID,
      name: 'demo-repo',
      description: 'My demo',
      creatorPeerId: PEER_A,
      ownerUsername: 'alice',
      allowForcePush: false,
      identityDocumentJson: '{}',
      createdAt: '2026-12-06T00:00:00Z',
      updatedAt: '2026-12-06T00:00:00Z',
    };

    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      const method = init?.method ?? 'GET';
      if (url.endsWith('/api/v1/auth/me')) {
        return jsonResponse({ username: 'alice', role: 'USER', createdAt: '2026-12-06T00:00:00Z' });
      }
      if (url.endsWith('/api/v1/p2p/status')) {
        return jsonResponse({ peerId: PEER_A, listenAddrs: [], connectedPeers: [] });
      }
      if (url.endsWith('/api/v1/repositories') && method === 'GET') {
        return jsonResponse([createdRepo]);
      }
      if (url.endsWith('/api/v1/repositories') && method === 'POST') {
        return jsonResponse(createdRepo, 201);
      }
      if (url.endsWith(`/api/v1/repositories/${RID}`)) {
        return jsonResponse(createdRepo);
      }
      if (url.includes(`/api/v1/repositories/${RID}/peers`)) {
        return jsonResponse([]);
      }
      if (url.includes(`/api/v1/repositories/${RID}/refs`)) {
        return jsonResponse([]);
      }
      if (url.includes(`/api/v1/repositories/${RID}/tree`)) {
        return jsonResponse([]);
      }
      if (url.includes(`/api/v1/repositories/${RID}/collaborators`)) {
        return jsonResponse([]);
      }
      return jsonResponse({}, 404);
    });

    renderApp(['/']);

    const peerInput = (await screen.findByLabelText(/creator peer id/i)) as HTMLInputElement;
    await waitFor(() => expect(peerInput.value).toBe(PEER_A));

    const user = userEvent.setup();
    await user.type(screen.getByLabelText(/repository name/i), 'demo-repo');
    await user.click(screen.getByRole('button', { name: /create repository/i }));

    expect(await screen.findByRole('heading', { name: 'demo-repo' })).toBeInTheDocument();
    expect(screen.getByText(/repository is empty/i)).toBeInTheDocument();
  });

  it('browses directory tree, text/binary blobs, commits, and manages collaborators/settings', async () => {
    localStorage.setItem(TOKEN_STORAGE_KEY, 'jwt-alice-123');

    let allowForcePush = false;
    let collaborators = [
      {
        username: 'bob',
        role: 'COLLABORATOR',
        addedBy: 'alice',
        createdAt: '2026-12-06T00:00:00Z',
      },
    ];

    const repoObj = () => ({
      rid: RID,
      name: 'code-repo',
      description: 'Code browse test',
      creatorPeerId: PEER_A,
      ownerUsername: 'alice',
      allowForcePush,
      identityDocumentJson: '{}',
      createdAt: '2026-12-06T00:00:00Z',
      updatedAt: '2026-12-06T00:00:00Z',
    });

    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      const method = init?.method ?? 'GET';

      if (url.endsWith('/api/v1/auth/me')) {
        return jsonResponse({ username: 'alice', role: 'USER', createdAt: '2026-12-06T00:00:00Z' });
      }
      if (url.endsWith(`/api/v1/repositories/${RID}`)) {
        return jsonResponse(repoObj());
      }
      if (url.endsWith(`/api/v1/repositories/${RID}/peers`)) {
        return jsonResponse([
          {
            peerId: PEER_A,
            refsDigest: 'b'.repeat(64),
            lastSigrefTimestamp: 1790000000,
            lastSyncedAt: '2026-12-06T00:00:00Z',
            hasLocalNamespace: true,
          },
        ]);
      }
      if (url.includes(`/api/v1/repositories/${RID}/refs`)) {
        return jsonResponse([{ peerId: PEER_A, refName: 'refs/heads/main', objectId: 'c'.repeat(40) }]);
      }
      if (url.includes(`/api/v1/repositories/${RID}/tree`) && url.includes('path=src')) {
        return jsonResponse([
          { name: 'App.ts', path: 'src/App.ts', type: 'BLOB', oid: 'd'.repeat(40), size: 22 },
          { name: 'logo.bin', path: 'src/logo.bin', type: 'BLOB', oid: 'e'.repeat(40), size: 4 },
        ]);
      }
      if (url.includes(`/api/v1/repositories/${RID}/tree`)) {
        return jsonResponse([
          { name: 'src', path: 'src', type: 'TREE', oid: 'f'.repeat(40), size: 0 },
        ]);
      }
      if (url.includes(`/api/v1/repositories/${RID}/blob`) && url.includes('path=src%2FApp.ts')) {
        return jsonResponse({
          path: 'src/App.ts',
          oid: 'd'.repeat(40),
          size: 22,
          binary: false,
          truncated: false,
          content: 'export const x = 42;',
        });
      }
      if (url.includes(`/api/v1/repositories/${RID}/blob`) && url.includes('path=src%2Flogo.bin')) {
        return jsonResponse({
          path: 'src/logo.bin',
          oid: 'e'.repeat(40),
          size: 4,
          binary: true,
          truncated: false,
          content: null,
        });
      }
      if (url.includes(`/api/v1/repositories/${RID}/commits`)) {
        return jsonResponse([
          {
            oid: '1'.repeat(40),
            shortOid: '1111111',
            shortMessage: 'feat: initial commit',
            fullMessage: 'feat: initial commit',
            authorName: 'Alice',
            authorEmail: 'alice@peerforge.local',
            commitTime: '2026-12-06T00:00:00Z',
            parentOids: [],
          },
        ]);
      }
      if (url.endsWith(`/api/v1/repositories/${RID}/collaborators`) && method === 'GET') {
        return jsonResponse(collaborators);
      }
      if (url.endsWith(`/api/v1/repositories/${RID}/collaborators`) && method === 'POST') {
        const body = JSON.parse(String(init?.body ?? '{}')) as { username: string };
        if (body.username === 'forbidden_user') {
          return jsonResponse({ status: 403, error: 'Forbidden', message: 'Only owner may add' }, 403);
        }
        const entry = {
          username: body.username,
          role: 'COLLABORATOR',
          addedBy: 'alice',
          createdAt: '2026-12-06T00:00:00Z',
        };
        collaborators = [...collaborators, entry];
        return jsonResponse(entry, 201);
      }
      if (url.endsWith(`/api/v1/repositories/${RID}/collaborators/bob`) && method === 'DELETE') {
        collaborators = collaborators.filter((c) => c.username !== 'bob');
        return new Response(null, { status: 204 });
      }
      if (url.endsWith(`/api/v1/repositories/${RID}/settings`) && method === 'PATCH') {
        const body = JSON.parse(String(init?.body ?? '{}')) as { allowForcePush: boolean };
        allowForcePush = body.allowForcePush;
        return jsonResponse({ rid: RID, allowForcePush });
      }
      return jsonResponse({}, 404);
    });

    renderApp([`/repos/${RID}`]);

    const user = userEvent.setup();
    expect(await screen.findByRole('button', { name: 'src/' })).toBeInTheDocument();

    // Navigate into src/ and open text & binary blobs
    await user.click(screen.getByRole('button', { name: 'src/' }));
    expect(await screen.findByRole('button', { name: 'App.ts' })).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'App.ts' }));
    expect(await screen.findByText('export const x = 42;')).toBeInTheDocument();

    await user.click(screen.getByRole('button', { name: 'logo.bin' }));
    expect(await screen.findByText(/binary file \(4 bytes\) — preview unavailable/i)).toBeInTheDocument();

    // Commits tab
    await user.click(screen.getByRole('tab', { name: /commits/i }));
    expect(await screen.findByText('feat: initial commit')).toBeInTheDocument();

    // Collaborators & Settings tab
    await user.click(screen.getByRole('tab', { name: /collaborators & settings/i }));
    expect(await screen.findByText('bob')).toBeInTheDocument();

    // Toggle force push
    await user.click(screen.getByRole('button', { name: /enable force push/i }));
    expect(await screen.findByText(/force push enabled/i)).toBeInTheDocument();

    // Remove bob
    await user.click(screen.getByRole('button', { name: /remove/i }));
    await waitFor(() => expect(screen.queryByText('bob')).not.toBeInTheDocument());

    // Add charlie
    await user.type(screen.getByLabelText(/collaborator username/i), 'charlie');
    await user.click(screen.getByRole('button', { name: /add collaborator/i }));
    expect(await screen.findByText('charlie')).toBeInTheDocument();

    // API error display (403)
    await user.type(screen.getByLabelText(/collaborator username/i), 'forbidden_user');
    await user.click(screen.getByRole('button', { name: /add collaborator/i }));
    expect(await screen.findByRole('alert')).toHaveTextContent('Only owner may add');
  });

  it('supports Pull Requests list, cross-peer creation, diff viewer, merge strategy, conflict error, and comments', async () => {
    localStorage.setItem(TOKEN_STORAGE_KEY, 'jwt-alice-123');
    const PEER_B = '12D3KooWPeeRBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBBB';

    const prs = [
      {
        id: 'pr-1',
        rid: RID,
        prNumber: 1,
        title: 'Existing Open PR',
        description: 'Initial PR' as string | null,
        authorUsername: 'alice',
        sourceRef: 'refs/heads/feat',
        sourcePeerId: null as string | null,
        targetRef: 'refs/heads/main',
        status: 'OPEN',
        mergedBy: null as string | null,
        mergedCommitOid: null as string | null,
        createdAt: '2026-12-06T00:00:00Z',
        updatedAt: '2026-12-06T00:00:00Z',
        mergedAt: null as string | null,
      },
    ];
    const comments: Array<{ id: string; authorUsername: string; body: string; createdAt: string }> = [];

    vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
      const url = String(input);
      const method = init?.method ?? 'GET';

      if (url.endsWith('/api/v1/auth/me')) {
        return jsonResponse({ username: 'alice', role: 'USER', createdAt: '2026-12-06T00:00:00Z' });
      }
      if (url.endsWith(`/api/v1/repositories/${RID}`)) {
        return jsonResponse({
          rid: RID,
          name: 'demo-repo',
          description: null,
          creatorPeerId: PEER_A,
          ownerUsername: 'alice',
          allowForcePush: false,
          identityDocumentJson: '{}',
          createdAt: '2026-12-06T00:00:00Z',
          updatedAt: '2026-12-06T00:00:00Z',
        });
      }
      if (url.endsWith(`/api/v1/repositories/${RID}/peers`)) {
        return jsonResponse([
          {
            peerId: PEER_B,
            refsDigest: 'abc',
            lastSigrefTimestamp: 1,
            lastSyncedAt: '2026-12-06T00:00:00Z',
            hasLocalNamespace: true,
          },
        ]);
      }
      if (url.includes(`/api/v1/repositories/${RID}/refs`)) {
        return jsonResponse([
          { peerId: null, refName: 'refs/heads/main', objectId: '1'.repeat(40) },
        ]);
      }
      if (url.includes(`/api/v1/repositories/${RID}/tree`)) {
        return jsonResponse([]);
      }
      if (url.endsWith(`/api/v1/repositories/${RID}/pulls`) && method === 'GET') {
        return jsonResponse(prs);
      }
      if (url.endsWith(`/api/v1/repositories/${RID}/pulls?status=MERGED`) && method === 'GET') {
        return jsonResponse(prs.filter((p) => p.status === 'MERGED'));
      }
      if (url.endsWith(`/api/v1/repositories/${RID}/pulls`) && method === 'POST') {
        const body = JSON.parse(String(init?.body ?? '{}')) as {
          title: string;
          description?: string;
          sourceRef: string;
          sourcePeerId?: string;
          targetRef: string;
        };
        const created = {
          id: 'pr-2',
          rid: RID,
          prNumber: 2,
          title: body.title,
          description: body.description ?? null,
          authorUsername: 'alice',
          sourceRef: `refs/heads/${body.sourceRef}`,
          sourcePeerId: body.sourcePeerId ?? null,
          targetRef: `refs/heads/${body.targetRef}`,
          status: 'OPEN',
          mergedBy: null,
          mergedCommitOid: null,
          createdAt: '2026-12-06T00:01:00Z',
          updatedAt: '2026-12-06T00:01:00Z',
          mergedAt: null,
        };
        prs.push(created);
        return jsonResponse(created, 201);
      }
      if (url.endsWith(`/api/v1/repositories/${RID}/pulls/2`) && method === 'GET') {
        return jsonResponse(prs.find((p) => p.prNumber === 2));
      }
      if (url.endsWith(`/api/v1/repositories/${RID}/pulls/2/diff`)) {
        return jsonResponse({
          prNumber: 2,
          baseOid: 'a'.repeat(40),
          sourceOid: 'b'.repeat(40),
          targetOid: 'a'.repeat(40),
          commits: [
            {
              oid: 'b'.repeat(40),
              shortOid: 'bbbbbbb',
              shortMessage: 'feat: peer B change',
              fullMessage: 'feat: peer B change',
              authorName: 'Peer B',
              authorEmail: 'peerb@peerforge.local',
              commitTime: '2026-12-06T00:00:00Z',
              parentOids: ['a'.repeat(40)],
            },
          ],
          files: [
            {
              oldPath: 'README.md',
              newPath: 'README.md',
              changeType: 'MODIFY',
              additions: 1,
              deletions: 0,
              binary: false,
              truncated: false,
              patch: '@@ -1 +1,2 @@\n hello\n+world\n',
            },
          ],
        });
      }
      if (url.endsWith(`/api/v1/repositories/${RID}/pulls/2/comments`) && method === 'GET') {
        return jsonResponse(comments);
      }
      if (url.endsWith(`/api/v1/repositories/${RID}/pulls/2/comments`) && method === 'POST') {
        const body = JSON.parse(String(init?.body ?? '{}')) as { body: string };
        const entry = {
          id: 'c-1',
          authorUsername: 'alice',
          body: body.body,
          createdAt: '2026-12-06T00:02:00Z',
        };
        comments.push(entry);
        return jsonResponse(entry, 201);
      }
      if (url.endsWith(`/api/v1/repositories/${RID}/pulls/2/merge`) && method === 'POST') {
        const body = JSON.parse(String(init?.body ?? '{}')) as { strategy?: string };
        if (body.strategy === 'FAST_FORWARD') {
          return jsonResponse(
            {
              status: 409,
              error: 'Conflict',
              message: 'Target branch has diverged; fast-forward merge is not possible',
            },
            409
          );
        }
        const target = prs.find((p) => p.prNumber === 2)!;
        target.status = 'MERGED';
        target.mergedBy = 'alice';
        target.mergedCommitOid = 'c'.repeat(40);
        return jsonResponse(target);
      }
      return jsonResponse({}, 404);
    });

    renderApp([`/repos/${RID}`]);
    const user = userEvent.setup();

    await user.click(await screen.findByRole('tab', { name: /pull requests/i }));
    expect(await screen.findByRole('button', { name: 'Existing Open PR' })).toBeInTheDocument();

    // Filter MERGED -> empty
    await user.click(screen.getByRole('button', { name: 'MERGED' }));
    expect(await screen.findByText(/no pull requests found/i)).toBeInTheDocument();

    // Create cross-peer PR
    await user.click(screen.getByRole('button', { name: /new pull request/i }));
    await user.type(screen.getByLabelText(/^title$/i), 'Cross-Peer PR');
    await user.type(screen.getByLabelText(/source ref/i), 'peer-b-feat');
    await user.type(screen.getByLabelText(/source peer id/i), PEER_B);
    await user.click(screen.getByRole('button', { name: /^create pull request$/i }));

    // PR Detail View + Diff Viewer
    expect(await screen.findByText('#2 Cross-Peer PR')).toBeInTheDocument();
    expect(screen.getByText('feat: peer B change')).toBeInTheDocument();
    expect(screen.getByText('README.md')).toBeInTheDocument();
    expect(screen.getByText(/\+world/)).toBeInTheDocument();

    // Add comment
    await user.type(screen.getByLabelText(/add a comment/i), 'Looks good to squash');
    await user.click(screen.getByRole('button', { name: /^comment$/i }));
    expect(await screen.findByText('Looks good to squash')).toBeInTheDocument();

    // Try FAST_FORWARD -> 409 Conflict
    await user.selectOptions(screen.getByLabelText(/strategy/i), 'FAST_FORWARD');
    await user.click(screen.getByRole('button', { name: /merge pull request/i }));
    expect(await screen.findByRole('alert')).toHaveTextContent(
      'Target branch has diverged; fast-forward merge is not possible'
    );

    // Switch to SQUASH -> MERGED
    await user.selectOptions(screen.getByLabelText(/strategy/i), 'SQUASH');
    await user.click(screen.getByRole('button', { name: /merge pull request/i }));
    expect(await screen.findByText(/pull request #2 merged \(SQUASH\)/i)).toBeInTheDocument();
  });
});
