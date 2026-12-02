"use strict";
const $=id=>document.getElementById(id);
const money=n=>"¥"+(Number(n||0)/100).toFixed(2);
const stateNames={UNPAID:"待支付",PAID:"待接单",PREPARING:"制作中",DELIVERING:"配送中",COMPLETED:"已完成",CANCELLED:"已取消",REJECTED:"已拒单",REFUND_PENDING:"退款处理中"};
const make=(tag,cls,text)=>{const el=document.createElement(tag);if(cls)el.className=cls;if(text!==undefined)el.textContent=text;return el;};
let auth="",actor="";
const errorMessages={committed_response_timeout_retry_same_key:"订单已提交但响应丢失，请点“核查上次提交”确认结果。",resource_version_changed:"数据已更新，请刷新后重试。",order_version_conflict:"订单状态已变化，请刷新后操作。",price_changed_review_cart:"商品价格已变化，请重新核对餐袋金额。",catalog_changed_review_cart:"菜单已变化，请刷新并核对后重新下单。",insufficient_stock:"库存不足，请减少数量或选择其他商品。",item_not_on_sale:"餐袋中有已下架商品，请先移除。",dish_not_on_sale:"菜品已下架，请重新选择。",shop_closed:"门店休息中，暂时无法下单。",below_minimum_order:"商品金额未达到门店起送价。",reminder_rate_limited:"已经通知商家，请稍后再催单。",resource_not_found:"记录不存在或不属于当前账号。",manager_required:"此操作需要店长权限。",data_conflict:"记录发生冲突，请刷新后检查。",idempotency_body_conflict:"请求编号已用于另一笔操作，请先核查原操作结果。"};
function credentials(name,password){actor=name;auth="Basic "+btoa(String.fromCharCode(...new TextEncoder().encode(name+":"+password)));}
Object.assign(errorMessages,{simulated_payment_disabled_for_sandbox:"当前为支付宝沙箱模式，请刷新页面后使用“支付宝沙箱支付”。",use_sandbox_refund_endpoint:"此订单需要通过支付宝沙箱确认退款，请刷新页面后操作。",alipay_sandbox_not_configured:"支付宝沙箱密钥尚未配置完整。",order_payment_expired:"订单已超时，请刷新订单状态后重新下单。",sandbox_provider_rejected:"支付宝沙箱尚未确认该操作，请完成收银台付款后查询；若持续失败请核对沙箱配置。"});
async function api(path,method="GET",body){
  let response;try{response=await fetch(path,{method,headers:{"Authorization":auth,"X-Takeaway-Local":"1",...(body===undefined?{}:{"Content-Type":"application/json"})},body:body===undefined?undefined:JSON.stringify(body)});}
  catch(e){throw Object.assign(new Error("网络中断，请先核查上次操作结果"),{status:0});}
  const type=response.headers.get("content-type")||"";
  const value=type.includes("json")?await response.json():await response.text();
  if(!response.ok){const code=value&&value.error;throw Object.assign(new Error(errorMessages[code]||(response.status===401?"账号或密码有误，或账号已停用。":response.status===403?"当前账号无权执行此操作。":response.status===400?"输入格式不正确，请检查各项内容。":"操作未完成："+(code||("HTTP "+response.status)))),{status:response.status,code});}
  return value;
}
function toast(message,error=false){const el=$("toast");el.textContent=message;el.className="toast"+(error?" error":"");el.hidden=false;clearTimeout(el.timer);el.timer=setTimeout(()=>el.hidden=true,6500);}
function action(label,fn,cls="button secondary"){const b=make("button",cls,label);b.type="button";b.addEventListener("click",()=>busy(b,fn));return b;}
async function busy(b,fn){if(b.disabled)return;b.disabled=true;try{await fn();}catch(e){toast(e.message,true);}finally{b.disabled=false;}}
function badge(status){return make("span","badge "+(status==="COMPLETED"||status==="ON"?"green":status==="CANCELLED"||status==="REJECTED"||status==="OFF"?"muted":""),stateNames[status]||({ON:"在售",OFF:"已下架"})[status]||status);}
function empty(text){return make("p","empty",text);}
function table(headers,rows){
  const wrap=make("div","table-wrap"),t=make("table");const head=make("thead"),tr=make("tr");headers.forEach(h=>tr.append(make("th","",h)));head.append(tr);t.append(head);
  const body=make("tbody");rows.forEach(row=>{const tr=make("tr");row.forEach(value=>{const td=make("td");if(value instanceof Node)td.append(value);else td.textContent=value??"—";tr.append(td);});body.append(tr);});t.append(body);wrap.append(t);return wrap;
}
function group(...nodes){const row=make("div","actions");row.append(...nodes);return row;}
function showDetail(title,content){
  const dialog=$("dialog");dialog.replaceChildren();dialog.append(group(make("h2","",title),action("关闭",()=>dialog.close(),"button ghost")));
  if(content instanceof Node)dialog.append(content);else dialog.append(make("pre","detail",JSON.stringify(content,null,2)));
  if(!dialog.open)dialog.showModal();
}
function formDialog(title,fields,save,options={}){
  const form=make("form","edit-form");
  fields.forEach(f=>{
    const label=make("label","field",f.label);let input;
    if(f.options){input=make("select");f.options.forEach(o=>{const option=make("option","",o.label??o);option.value=o.value??o;input.append(option);});}
    else input=make(f.type==="textarea"?"textarea":"input");
    input.name=f.name;if(f.type&&f.type!=="textarea"&&!f.options)input.type=f.type;
    if(f.type==="checkbox")input.checked=Boolean(f.value);else if(f.value!==undefined)input.value=f.value;
    if(f.required)input.required=true;if(f.min!==undefined)input.min=f.min;if(f.max!==undefined)input.max=f.max;
    if(f.step)input.step=f.step;if(f.readOnly)input.readOnly=true;if(f.hint)label.append(make("small","hint",f.hint));label.append(input);form.append(label);
  });
  const button=make("button","button",options.submitLabel||"保存");button.type="submit";form.append(button);
  form.addEventListener("submit",e=>{e.preventDefault();busy(button,async()=>{
    const value={};fields.forEach(f=>{const input=form.elements.namedItem(f.name);value[f.name]=f.type==="checkbox"?input.checked:f.type==="number"?Number(input.value):input.value;});
    await save(value);$("dialog").close();toast(options.successMessage||"已保存");});});showDetail(title,form);
}
function block(title,subtitle){const section=make("section","panel");const heading=make("div","section-head");heading.append(make("h2","",title));if(subtitle)heading.append(make("span","hint",subtitle));section.append(heading);return section;}
function key(prefix){return prefix+"-"+crypto.randomUUID();}
function dateText(value){return String(value||"").replace("T"," ").replace("Z"," UTC").slice(0,24);}
