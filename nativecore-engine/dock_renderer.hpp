#pragma once
#include <d3d11.h>
#include <d3dcompiler.h>
#include <wrl/client.h>
#include <cstdint>
#include <cstring>
#include <memory>

// All DXGI calls run on the frame worker, never on the AWT event thread.
class DockRenderer {
    template<class T> using Ptr = Microsoft::WRL::ComPtr<T>;
    Ptr<ID3D11Device> device;
    Ptr<ID3D11DeviceContext> context;
    Ptr<IDXGISwapChain> swap;
    Ptr<ID3D11RenderTargetView> target;
    Ptr<ID3D11VertexShader> vertex;
    Ptr<ID3D11PixelShader> pixel;
    Ptr<ID3D11SamplerState> sampler;
    Ptr<ID3D11ShaderResourceView> image, mask;
    UINT width = 0, height = 0;
    int sourceW = 0, sourceH = 0;
    uint64_t uploaded = 0;

    static constexpr char shader[] = R"(
        Texture2D screen : register(t0);
        Texture2D bezel : register(t1);
        SamplerState linearClamp : register(s0);
        float4 vs(uint id : SV_VertexID, out float2 uv : TEXCOORD0) : SV_Position {
            uv = float2((id << 1) & 2, id & 2);
            return float4(uv * float2(2,-2) + float2(-1,1), 0, 1);
        }
        float4 ps(float4 pos : SV_Position, float2 uv : TEXCOORD0) : SV_Target {
            float4 overlay = bezel.Sample(linearClamp, uv);
            return float4(lerp(screen.Sample(linearClamp, uv).rgb, overlay.rgb, overlay.a), 1);
        }
    )";

    bool texture(Ptr<ID3D11ShaderResourceView>& view, int w, int h, const uint8_t* data) {
        D3D11_TEXTURE2D_DESC desc{};
        desc.Width = w;
        desc.Height = h;
        desc.MipLevels = desc.ArraySize = desc.SampleDesc.Count = 1;
        desc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
        desc.BindFlags = D3D11_BIND_SHADER_RESOURCE;
        desc.Usage = data ? D3D11_USAGE_IMMUTABLE : D3D11_USAGE_DEFAULT;
        D3D11_SUBRESOURCE_DATA init{data, UINT(w * 4), 0};
        Ptr<ID3D11Texture2D> tex;
        return SUCCEEDED(device->CreateTexture2D(&desc, data ? &init : nullptr, &tex)) &&
            SUCCEEDED(device->CreateShaderResourceView(tex.Get(), nullptr, view.ReleaseAndGetAddressOf()));
    }

public:
    HWND window = nullptr;
    bool open(HWND hwnd) {
        DXGI_SWAP_CHAIN_DESC desc{};
        desc.OutputWindow = hwnd;
        desc.Windowed = TRUE;
        desc.BufferDesc.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
        desc.SampleDesc.Count = 1;
        desc.BufferUsage = DXGI_USAGE_RENDER_TARGET_OUTPUT;
        desc.BufferCount = 2;
        desc.SwapEffect = DXGI_SWAP_EFFECT_FLIP_DISCARD;
        if (FAILED(D3D11CreateDeviceAndSwapChain(nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr, 0,
                nullptr, 0, D3D11_SDK_VERSION, &desc, &swap, &device, nullptr, &context))) return false;
        Ptr<IDXGIDevice1> dxgi;
        if (SUCCEEDED(device.As(&dxgi))) dxgi->SetMaximumFrameLatency(1);
        Ptr<ID3DBlob> vs, ps;
        if (FAILED(D3DCompile(shader, sizeof(shader)-1, nullptr, nullptr, nullptr, "vs", "vs_4_0", 0, 0, &vs, nullptr)) ||
            FAILED(D3DCompile(shader, sizeof(shader)-1, nullptr, nullptr, nullptr, "ps", "ps_4_0", 0, 0, &ps, nullptr)) ||
            FAILED(device->CreateVertexShader(vs->GetBufferPointer(), vs->GetBufferSize(), nullptr, &vertex)) ||
            FAILED(device->CreatePixelShader(ps->GetBufferPointer(), ps->GetBufferSize(), nullptr, &pixel))) return false;
        D3D11_SAMPLER_DESC filter{};
        filter.Filter = D3D11_FILTER_MIN_MAG_MIP_LINEAR;
        filter.AddressU = filter.AddressV = filter.AddressW = D3D11_TEXTURE_ADDRESS_CLAMP;
        filter.ComparisonFunc = D3D11_COMPARISON_NEVER;
        filter.MaxLOD = D3D11_FLOAT32_MAX;
        if (FAILED(device->CreateSamplerState(&filter, &sampler))) return false;
        context->IASetPrimitiveTopology(D3D11_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
        context->VSSetShader(vertex.Get(), nullptr, 0);
        context->PSSetShader(pixel.Get(), nullptr, 0);
        context->PSSetSamplers(0, 1, sampler.GetAddressOf());
        window = hwnd;
        return true;
    }

    void invalidateMask() { mask.Reset(); }

    bool resize(UINT w, UINT h) {
        if (width == w && height == h) return true;
        context->OMSetRenderTargets(0, nullptr, nullptr);
        target.Reset();
        Ptr<ID3D11Texture2D> back;
        if (FAILED(swap->ResizeBuffers(0, w, h, DXGI_FORMAT_UNKNOWN, 0)) ||
            FAILED(swap->GetBuffer(0, IID_PPV_ARGS(&back))) ||
            FAILED(device->CreateRenderTargetView(back.Get(), nullptr, &target))) return false;
        D3D11_VIEWPORT viewport{0, 0, float(w), float(h), 0, 1};
        context->RSSetViewports(1, &viewport);
        width = w;
        height = h;
        return true;
    }

    bool upload(const uint8_t* rgba, int w, int h, uint64_t sequence) {
        if (sourceW != w || sourceH != h) {
            if (!texture(image, w, h, nullptr)) return false;
            sourceW = w;
            sourceH = h;
        } else if (uploaded == sequence) return true;
        Ptr<ID3D11Resource> resource;
        image->GetResource(&resource);
        context->UpdateSubresource(resource.Get(), 0, nullptr, rgba, w * 4, 0);
        uploaded = sequence;
        return true;
    }

    HRESULT present(const uint8_t* overlay, int w, int h) {
        if (overlay && !mask && !texture(mask, w, h, overlay)) return E_FAIL;
        ID3D11ShaderResourceView* layers[] = {image.Get(), overlay ? mask.Get() : nullptr};
        context->PSSetShaderResources(0, 2, layers);
        context->OMSetRenderTargets(1, target.GetAddressOf(), nullptr);
        context->Draw(3, 0);
        return swap->Present(0, DXGI_PRESENT_DO_NOT_WAIT);
    }

    ~DockRenderer() {
        if (context) {
            context->ClearState();
            context->Flush();
        }
    }
};
