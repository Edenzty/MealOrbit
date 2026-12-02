"use strict";
let customer=null,serviceInfo=null,shopId=1,catalogData=null,cart=null,addresses=[],currentCategory="",searchQuery="",page=new URLSearchParams(location.search).get("view")==="orders"?"history":"menu",pendingCheckout=null,historyPage=1;
const sandboxMode=()=>(customer?.payment_mode||serviceInfo?.payment_mode)==="alipay-sandbox";
function pendingUI(){ $("pending").hidden=!pendingCheckout; }
function savePending(payload){pendingCheckout=payload;const name="takeaway-pending-"+actor;if(payload)sessionStorage.setItem(name,JSON.stringify(payload));else sessionStorage.removeItem(name);pendingUI();}
const capi=(tail,method="GET",body)=>api("/api/customer/"+tail,method,body);
function login(afterLogin){
 formDialog("登录点餐账号",[{name:"username",label:"演示账号 alice / bob",value:"alice",required:true},{name:"password",label:"密码",type:"password",value:"TakeawayDemo!2026",required:true}],async v=>{
  credentials(v.username,v.password);customer=await capi("profile");$("signIn").textContent=customer.username+" · 退出";
  try{pendingCheckout=JSON.parse(sessionStorage.getItem("takeaway-pending-"+actor)||"null");}catch{pendingCheckout=null;}pendingUI();await render();if(typeof afterLogin==="function")await afterLogin();
 },{submitLabel:"登录",successMessage:typeof afterLogin==="function"?"登录成功，商品已加入餐袋":"登录成功"});
}
function requireLogin(){if(customer)return true;login();return false;}
async function render(){document.body.dataset.customerPage=page;for(const [id,target] of [["menuTab","menu"],["historyTab","history"],["addressTab","address"]]){$(id).classList.toggle("active",target===page);if(target===page)$(id).setAttribute("aria-current","page");else $(id).removeAttribute("aria-current");}if(page==="menu")await renderMenu();else if(page==="history")await history();else await addressPage();}
async function loadCart(){if(customer){[cart,addresses]=await Promise.all([capi("cart?shopId="+shopId),capi("addresses")]);}else{cart=null;addresses=[];}}
async function renderMenu(){
 const [shops,data,infoData]=await Promise.all([api("/api/public/shops"),api("/api/public/catalog?shopId="+shopId),api("/api/public/info")]);catalogData=data;serviceInfo=infoData;await loadCart();
 const view=$("customerView");view.replaceChildren();const mode=make("p","note payment-mode",sandboxMode()?"支付宝沙箱演示 · 使用沙箱买家与测试余额 · 不配送实物":"本地点餐演示 · 使用模拟支付 · 不配送实物");mode.setAttribute("role","status");view.append(mode);
 const bar=make("div","store-bar"),store=make("div","store-info"),icon=make("img","store-icon");icon.src="/assets/brand-mark.svg";icon.alt="";icon.width=48;icon.height=48;
 const info=make("div");info.append(make("h2","",data.shop.name),make("p","hint",data.shop.announcement+" · 配送 "+money(data.shop.delivery_fee_cents)+" · 起送 "+money(data.shop.min_order_cents)));store.append(icon,info);
 const select=make("select");select.setAttribute("aria-label","选择门店");shops.forEach(s=>{const op=make("option","",s.name);op.value=s.id;select.append(op);});select.value=shopId;select.onchange=()=>{shopId=Number(select.value);currentCategory="";searchQuery="";renderMenu().catch(e=>toast(e.message,true));};
 const state=make("span","store-state"+(data.shop.open_flag===1?"":" closed"),data.shop.open_flag===1?"营业中":"休息中");bar.append(store,group(state,select));view.append(bar);
 const layout=make("div","menu-layout"),menu=make("section","menu-section"),tabs=make("div","category-tabs"),grid=make("div","food-grid"),heading=make("div","menu-heading"),title=make("div"),count=make("p","hint");menu.id="menuSection";
 title.append(make("p","eyebrow","今天想吃点什么？"),make("h2","","你的好胃口，从这里开始"),count);
 const search=make("input","menu-search");search.type="search";search.placeholder="找一道喜欢的菜";search.setAttribute("aria-label","搜索菜品或套餐");search.value=searchQuery;heading.append(title,search);
 const categories=[{id:"",name:"全部"},...data.categories];categories.forEach(c=>{const b=action(c.name,async()=>{currentCategory=c.id;await renderMenu();},currentCategory===c.id?"active":"");b.setAttribute("aria-pressed",String(currentCategory===c.id));tabs.append(b);});
 const allProducts=[...data.bundles.map(b=>({...b,kind:"BUNDLE",ref:b.id})),...data.dishes.map(d=>({...d,kind:"DISH",ref:d.sku}))].sort((a,b)=>Number(a.ref.startsWith("N-SBX"))-Number(b.ref.startsWith("N-SBX")));
 function paintFoods(){
  grid.replaceChildren();const needle=searchQuery.trim().toLowerCase(),products=allProducts.filter(i=>(!currentCategory||i.category_id===currentCategory)&&(!needle||(i.name+" "+(i.description||"")).toLowerCase().includes(needle)));
  count.textContent=products.length+" 款可选 · 菜品与套餐按当前门店展示";
  for(const item of products){
   const asset=menuAsset(item.kind,item.ref),card=make("article","food-card"+(item.available?"":" is-unavailable")),art=make("div","food-media");
   art.append(productImage(item.kind,item.ref,item.name),make("span","food-kind",asset.tag));
   const content=make("div","food-content");content.append(make("h3","",item.name),make("p","food-description",item.description||asset.description));
   const bottom=make("div","food-bottom"),price=make("div","food-price"),button=action(item.available?"加入餐袋":"暂时售罄",()=>addMenuItem(item),"button add-to-cart");button.disabled=!item.available;button.setAttribute("aria-label","添加"+item.name);
   price.append(make("strong","",money(item.price_cents)),make("small","",item.kind==="BUNDLE"?"/ 套":"/ 份"));bottom.append(price,button);content.append(bottom,make("p","stock-hint","当前可售 "+item.stock+" 份"));card.append(art,content);grid.append(card);
  }
  if(!products.length)grid.append(empty(needle?"没有找到这道菜，换个关键词试试。":"这个分类暂时没有在售商品"));
 }
 search.oninput=()=>{searchQuery=search.value;paintFoods();};paintFoods();menu.append(heading,tabs,grid);const aside=make("aside","cart-box");aside.id="mealBag";aside.setAttribute("aria-label","我的餐袋");aside.append(cartPanel());layout.append(menu,aside);view.append(layout);
}
async function updateLine(kind,referenceId,quantity){cart=await capi("cart","POST",{shopId,kind,referenceId,quantity,expectedVersion:cart.version});await renderMenu();}
async function addMenuItem(item){
 if(!customer){login(()=>addMenuItem(item));return;}
 if(pendingCheckout)throw new Error("请先核查上次提交");
 const existing=cart.items.find(l=>l.kind===item.kind&&l.reference_id===item.ref);
 await updateLine(item.kind,item.ref,(existing?.quantity||0)+1);toast(item.name+"已加入餐袋");
}
function checkoutBlockReason(){
 if(pendingCheckout)return "请先核查上次提交的订单";
 if(!cart.items.length)return "先点击菜品旁的“加入餐袋”，再提交订单。";
 if(!cart.open)return "门店休息中，暂时不能下单。";
 if(cart.items.some(i=>!i.available))return "餐袋内有已下架商品，请先移除。";
 if(!addresses.length)return "请先添加收货地址。";
 if(cart.subtotal_cents<cart.minimum_cents)return "还差"+money(cart.minimum_cents-cart.subtotal_cents)+"达到起送价，配送费不计入起送金额。";
 return "";
}
function cartPanel(){
 const panel=block("我的餐袋",customer?customer.username:"登录后保存餐袋");const count=make("span","bag-count",customer?cart.items.reduce((sum,i)=>sum+i.quantity,0):0);panel.querySelector("h2").append(count);
 if(!customer){panel.append(empty("登录后即可点餐"),action("登录",login));return panel;}
 if(!cart.items.length)panel.append(empty("餐袋空空，选一份喜欢的吧"));
 cart.items.forEach(line=>{const row=make("div","cart-line"),top=make("div"),bottom=make("div");top.append(productCell(line.kind,line.reference_id,line.name),make("span","line-amount",money(line.subtotal_cents)));
 const controls=group(action("−",async()=>{if(pendingCheckout)throw new Error("请先核查上次提交");await updateLine(line.kind,line.reference_id,line.quantity-1);}),make("span","quantity",line.quantity),action("+",async()=>{if(pendingCheckout)throw new Error("请先核查上次提交");await updateLine(line.kind,line.reference_id,line.quantity+1);}));
 bottom.append(make("span","hint",line.available?"": "商品已下架"),controls);row.append(top,bottom);panel.append(row);});
 const line=(title,value,cls="")=>{const row=make("div","cart-total "+cls);row.append(make("span","",title),make("strong","",money(value)));return row;};
 panel.append(line("商品小计",cart.subtotal_cents),line("配送费",cart.delivery_fee_cents),line("合计",cart.total_cents,"final"));
 const address=make("select");address.id="deliveryAddress";address.setAttribute("aria-label","收货地址");addresses.forEach(a=>{const option=make("option","",a.contact_name+" · "+a.area+" "+a.detail);option.value=a.id;address.append(option);});panel.append(make("label","","送到"),address,action("管理收货地址",async()=>{page="address";await render();},"button ghost"));
 const remark=make("textarea");remark.id="remark";remark.placeholder="口味、配送等备注（选填）";remark.maxLength=300;remark.setAttribute("aria-label","订单备注");panel.append(remark);
 const timeout=make("input");timeout.type="checkbox";timeout.id="timeout";const label=make("label","actions","演练：提交成功后丢失响应");label.prepend(timeout);const debug=make("details","debug-options");debug.append(make("summary","","下单异常演练"),label);panel.append(debug);
 const reason=checkoutBlockReason(),submit=action(pendingCheckout?"等待核查上次提交":!cart.items.length?"先添加商品再下单":!cart.open?"门店休息中":!addresses.length?"请先添加收货地址":cart.subtotal_cents<cart.minimum_cents?"还差"+money(cart.minimum_cents-cart.subtotal_cents)+"起送":"提交订单 · "+money(cart.total_cents),checkout,"button checkout-button");
 submit.disabled=!!reason;submit.title=reason;
 if(reason){const explanation=make("p","hint checkout-reason",reason);explanation.setAttribute("role","status");panel.append(explanation);}
 panel.append(submit,make("p","hint",sandboxMode()?"支付宝沙箱支付，使用沙箱买家账号和虚拟余额。":"服务端核价与扣库存；支付为本地模拟。"));return panel;
}
async function checkout(){
 if(!customer||pendingCheckout)return;const address=addresses.find(a=>a.id===$("deliveryAddress").value);if(!address)throw new Error("请先添加收货地址");
 const payload={shopId,addressId:address.id,addressVersion:address.version,cartVersion:cart.version,expectedTotalCents:cart.total_cents,remark:$("remark").value,requestKey:key("checkout"),simulateTimeout:$("timeout").checked};
 savePending(payload);await submitPending();
}
async function submitPending(){
 if(!pendingCheckout)return;try{const result=await capi("checkout","POST",pendingCheckout);savePending(null);toast(result.replayed?"已核查：订单已创建，未重复扣库存":sandboxMode()?"下单成功，请使用支付宝沙箱支付":"下单成功，请进行模拟支付");page="history";await render();}
 catch(e){if([400,409,422].includes(e.status)){savePending(null);await loadCart();}else toast("结果待确认，请使用“核查上次提交”。原请求编号已保留。",true);if(page==="menu")await renderMenu();throw e;}
}
async function history(){
 if(!requireLogin())return;const r=await capi("orders?page="+historyPage+"&size=10");const view=$("customerView");view.replaceChildren();const title=make("div","customer-title");title.append(make("h2","","我的订单"),action("刷新订单",history));view.append(title);
 if(!r.items.length)view.append(empty("暂无订单，先去选一份喜欢的餐吧。"));
 for(const o of r.items){
  const card=make("article","order-card"),head=make("div","section-head");head.append(make("strong","order-id",o.id),badge(o.status));const buttons=[action("查看详情",()=>orderDetail(o.id))];
  if(o.status==="UNPAID"){
    if(sandboxMode())buttons.push(action("支付宝沙箱支付 "+money(o.total_cents),()=>sandboxPayment(o),"button"),action("查询支付结果",()=>checkSandboxPayment(o.id)));
    else if(customer.payment_mode==="simulation_only")buttons.push(action("模拟支付 "+money(o.total_cents),async()=>{await capi("orders/"+o.id+"/pay","POST",{eventId:key("pay")});toast("模拟支付成功");await history();},"button"));
    buttons.push(action("取消订单",async()=>{await capi("orders/"+o.id+"/cancel","POST",{expectedVersion:o.version,reason:"顾客取消"});await history();},"button danger"));
  }
  if(["PAID","PREPARING","DELIVERING"].includes(o.status))buttons.push(action("催一下",async()=>{await capi("orders/"+o.id+"/remind","POST",{requestKey:key("remind")});toast("已通知商家，请勿频繁催单");}));
  if(o.status==="DELIVERING")buttons.push(action("确认收货",async()=>{await capi("orders/"+o.id+"/receive","POST",{expectedVersion:o.version});await history();},"button"));
  buttons.push(action("再来一单",async()=>{if(pendingCheckout)throw new Error("请先核查上次提交");const c=await capi("cart?shopId="+o.shop_id);await capi("orders/"+o.id+"/reorder","POST",{expectedCartVersion:c.version});shopId=o.shop_id;page="menu";await render();toast("已按当前售价加入餐袋");}));
  card.append(head,make("p","","下单时间："+dateText(o.created_at)+" · 金额："+money(o.total_cents)),group(...buttons));view.append(card);
 }
 view.append(group(action("上一页",async()=>{historyPage=Math.max(1,historyPage-1);await history();}),make("span","hint","共 "+r.total+" 单"),action("下一页",async()=>{if(historyPage*10<r.total){historyPage++;await history();}})));
}
async function orderDetail(id){
 const o=await capi("orders/"+id),box=make("div");box.append(make("p","note",(stateNames[o.status]||o.status)+" · "+money(o.total_cents)),make("p","hint","配送至："+o.address.contact_name+" "+o.address.phone+" / "+o.address.area+" "+o.address.detail),make("p","hint","备注："+(o.remark||"无")),table(["商品","数量","单价"],o.items.map(i=>[productCell(i.kind,i.reference_id,i.name),i.quantity,money(i.unit_cents)])));
 if(o.refunds.length)box.append(make("p","note",(sandboxMode()?"支付宝沙箱已确认退款：":"商家已拒单并记录模拟退款：")+money(o.refunds[0].amount_cents)+" · "+o.refunds[0].reason));showDetail("订单详情",box);
}
async function checkSandboxPayment(id){
 const result=await capi("orders/"+id+"/sandbox-payment/query","POST",{});
 const paid=result.status==="PAID"||result.state==="PAID";
 if(paid){$("dialog").close();toast("支付宝沙箱已确认支付");await history();}
 else if(result.state==="REVIEW_REQUIRED")toast("平台已付款，但本地订单已关闭，需要核查后处理。",true);
 else toast(result.state==="NOT_CREATED"?"请先打开沙箱收银台并使用沙箱买家完成付款。":"平台状态："+(result.state||"等待确认"));
 return result;
}
async function sandboxPayment(order){
 const box=make("div"),notice=make("p","note","订单 "+order.id+" · "+money(order.total_cents));
 box.append(notice,make("p","note","请在电脑收银台选择“账号登录/付款”，输入沙箱买家账号及页面要求的密码。普通支付宝不能扫描沙箱付款码；扫码需要沙箱支付宝客户端。"),make("p","hint","沙箱买家账号和密码在支付宝开放平台的沙箱账号页查看，与本地点餐账号 alice 不同。完成付款后回到此页查询平台结果。"));
 if(order.expires_at)box.append(make("p","hint","本地订单付款截止（北京时间）："+new Date(order.expires_at).toLocaleString("zh-CN",{timeZone:"Asia/Shanghai",hour12:false})+"。超时请重新下单，旧二维码不能继续付款。"));
 showDetail("支付宝沙箱支付",box);
 try{
   const result=await capi("orders/"+order.id+"/sandbox-payment/page","POST",{}),url=new URL(result.sandbox_page_url);
   if(url.origin!=="https://openapi-sandbox.dl.alipaydev.com"||url.pathname!=="/gateway.do")throw new Error("付款入口不是支付宝沙箱");
   const link=make("a","button","打开支付宝沙箱收银台");link.href=url.href;link.target="_blank";link.rel="noopener noreferrer";
   box.append(group(link,action("查询支付结果",()=>checkSandboxPayment(order.id))),make("p","hint","收银台付款后请查询，页面跳转本身不代表支付成功。"));
 }catch(error){box.append(make("p","note",error.message));throw error;}
}
async function addressPage(){
 if(!requireLogin())return;addresses=await capi("addresses");const view=$("customerView");view.replaceChildren();const heading=make("div","customer-title");heading.append(make("h2","","收货地址"),action("新增地址",()=>editAddress()));const grid=make("div","address-grid");
 addresses.forEach(a=>{const card=make("article","address-card");card.append(make("h3","",a.contact_name+" "+(a.default_flag===1?"· 默认地址":"")),make("p","",a.phone),make("p","",a.area+" "+a.detail),group(action("编辑",()=>editAddress(a)),action("删除",async()=>{await capi("addresses/"+a.id+"?version="+a.version,"DELETE");await addressPage();},"button danger")));grid.append(card);});
 if(!addresses.length)grid.append(empty("添加一个收货地址后，即可下单"));view.append(heading,grid);
}
function editAddress(a){formDialog(a?"编辑收货地址":"新增收货地址",[{name:"contactName",label:"联系人",required:true,value:a?.contact_name||""},{name:"phone",label:"手机号",required:true,value:a?.phone||""},{name:"area",label:"所在地区",required:true,value:a?.area||""},{name:"detail",label:"详细地址",required:true,value:a?.detail||""},{name:"primary",label:"设为默认地址",type:"checkbox",value:a?a.default_flag===1:true}],async v=>{await capi("addresses"+(a?"/"+a.id:""),a?"PUT":"POST",{...v,...(a?{expectedVersion:a.version}:{})});await addressPage();});}
$("menuTab").onclick=()=>busy($("menuTab"),async()=>{page="menu";await render();});
$("historyTab").onclick=()=>busy($("historyTab"),async()=>{page="history";await render();});
$("addressTab").onclick=()=>busy($("addressTab"),async()=>{page="address";await render();});
$("signIn").onclick=()=>{if(customer){customer=null;auth="";pendingCheckout=null;pendingUI();$("signIn").textContent="登录";page="menu";render().catch(e=>toast(e.message,true));}else login();};
$("recover").onclick=()=>busy($("recover"),submitPending);
render().catch(e=>toast(e.message,true));
