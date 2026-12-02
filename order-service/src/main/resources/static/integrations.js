"use strict";
const el=id=>document.getElementById(id);
const show=(id,value)=>el(id).textContent=JSON.stringify(value,null,2);
function headers(){return {"Authorization":"Basic "+btoa(el("username").value+":"+el("password").value),"X-Takeaway-Local":"1","Content-Type":"application/json"};}
async function call(path,method="GET",body){const r=await fetch(path,{method,headers:headers(),body:body===undefined?undefined:JSON.stringify(body)});const x=await r.json();if(!r.ok)throw new Error(x.error||"HTTP "+r.status);return x;}
function bind(id,target,work){el(id).addEventListener("click",async()=>{el(id).disabled=true;try{await work();}catch(error){show(target,{error:error.message});}finally{el(id).disabled=false;}});}
function oid(){const id=el("orderId").value.trim();if(!/^[A-Za-z0-9_-]{5,64}$/.test(id))throw new Error("请先填写订单编号");return encodeURIComponent(id);}
async function status(){show("status",await call("/api/public/integrations"));}
bind("refresh","status",status);
bind("messages","messageResult",async()=>show("messageResult",await call("/api/merchant/integrations/messaging")));
bind("publish","messageResult",async()=>{await call("/api/outbox/dispatch","POST",{simulateAckLost:false});show("messageResult",await call("/api/merchant/integrations/messaging"));});
bind("loadOrders","paymentResult",async()=>{const orders=await call("/api/customer/orders");show("paymentResult",orders);const first=orders.items.find(o=>o.status==="UNPAID");if(first)el("orderId").value=first.id||first.order_id;});
bind("precreate","paymentResult",async()=>{const id=oid();show("paymentResult",await call("/api/customer/orders/"+id+"/sandbox-payment","POST",{}));const response=await fetch("/api/customer/orders/"+id+"/sandbox-payment/qr",{headers:headers()});if(!response.ok)throw new Error("二维码读取失败");if(el("qr").src.startsWith("blob:"))URL.revokeObjectURL(el("qr").src);el("qr").src=URL.createObjectURL(await response.blob());el("qr").hidden=false;});
bind("queryPay","paymentResult",async()=>show("paymentResult",await call("/api/customer/orders/"+oid()+"/sandbox-payment/query","POST",{})));
bind("webPay","paymentResult",async()=>{const result=await call("/api/customer/orders/"+oid()+"/sandbox-payment/page","POST",{});const url=new URL(result.sandbox_page_url);if(url.origin!=="https://openapi-sandbox.dl.alipaydev.com"||url.pathname!=="/gateway.do")throw new Error("付款地址不是沙箱网关");el("payPage").href=url.href;el("payPage").hidden=false;show("paymentResult",{order_id:result.order_id,next:"点击上方沙箱入口，使用沙箱买家账号；回来后查询平台结果。"});});
async function refund(queryOnly){const id=oid();const order=await call("/api/merchant/orders/"+id);show("refundResult",await call("/api/merchant/orders/"+id+"/sandbox-refund","POST",{expectedVersion:order.version,reason:el("reason").value,queryOnly}));}
bind("refund","refundResult",()=>refund(false));bind("queryRefund","refundResult",()=>refund(true));status().catch(error=>show("status",{error:error.message}));
