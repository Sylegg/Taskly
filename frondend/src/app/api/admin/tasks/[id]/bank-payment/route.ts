import { NextResponse } from 'next/server';
import { adminSession, callBackend, failure, ApiError } from '@/lib/admin-api';

type Context = { params: Promise<{ id: string }> };

async function payment(request: Request, { params }: Context, method: 'GET' | 'POST') {
  try {
    if (method === 'POST' && request.headers.get('sec-fetch-site') === 'cross-site') {
      throw new ApiError('Yêu cầu không hợp lệ.', 403);
    }
    const { id } = await params;
    if (!/^[0-9a-f]{8}(?:-[0-9a-f]{4}){3}-[0-9a-f]{12}$/i.test(id)) {
      throw new ApiError('Mã công việc không hợp lệ.', 400);
    }
    const { access } = await adminSession();
    const data = await callBackend(`/admin/tasks/${id}/bank-payment`, method, undefined, access);
    return NextResponse.json({ data });
  } catch (error) {
    return failure(error);
  }
}

export const GET = (request: Request, context: Context) => payment(request, context, 'GET');
export const POST = (request: Request, context: Context) => payment(request, context, 'POST');
